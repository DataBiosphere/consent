package org.broadinstitute.consent.integration;

import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.options;

import com.github.tomakehurst.wiremock.WireMockServer;
import io.dropwizard.core.setup.Environment;
import io.dropwizard.jdbi3.JdbiFactory;
import io.dropwizard.testing.ConfigOverride;
import io.dropwizard.testing.ResourceHelpers;
import io.dropwizard.testing.junit5.DropwizardAppExtension;
import io.dropwizard.testing.junit5.DropwizardExtensionsSupport;
import jakarta.ws.rs.client.Client;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;
import org.broadinstitute.consent.http.ConsentApplication;
import org.broadinstitute.consent.http.configurations.ConsentConfiguration;
import org.broadinstitute.consent.http.db.DAOTestHelper;
import org.broadinstitute.consent.http.db.DacDAO;
import org.broadinstitute.consent.http.db.InstitutionDAO;
import org.broadinstitute.consent.http.db.UserDAO;
import org.broadinstitute.consent.http.db.UserRoleDAO;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.Dac;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.util.ConsentLogger;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.gson2.Gson2Config;
import org.jdbi.v3.gson2.Gson2Plugin;
import org.jdbi.v3.guava.GuavaPlugin;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

@ExtendWith(DropwizardExtensionsSupport.class)
public abstract class ContainerTests implements ConsentLogger {

  /**
   * PostgreSQL container started once per JVM. Static fields are initialized top-to-bottom, so the
   * container is running before {@code APPLICATION} is constructed. Testcontainers registers a JVM
   * shutdown hook via Ryuk, so no explicit {@code @AfterAll} teardown is required.
   */
  @SuppressWarnings("resource")
  private static final PostgreSQLContainer POSTGRES =
      new PostgreSQLContainer(DAOTestHelper.POSTGRES_IMAGE)
          .withCommand("postgres -c max_connections=20")
          .waitingFor(Wait.forListeningPorts());

  /**
   * WireMock server that stands in for every external service (Sam, ECM, GCS, etc.). It listens on
   * a free port, so several test JVMs can run at the same time. Subclass tests stub specific paths
   * on this server before making authenticated API calls.
   */
  protected static final WireMockServer WIRE_MOCK = new WireMockServer(options().dynamicPort());

  static {
    POSTGRES.start();
    WIRE_MOCK.start();
  }

  private static final String WIRE_MOCK_URL = WIRE_MOCK.baseUrl() + "/";

  public static final DropwizardAppExtension<ConsentConfiguration> APPLICATION =
      new DropwizardAppExtension<>(
          ConsentApplication.class,
          ResourceHelpers.resourceFilePath("consent-ci.yaml"),
          ConfigOverride.config("server.applicationConnectors[0].port", "0"),
          ConfigOverride.config("server.adminConnectors[0].port", "0"),
          ConfigOverride.config("database.driverClass", POSTGRES.getDriverClassName()),
          ConfigOverride.config("database.url", POSTGRES.getJdbcUrl()),
          ConfigOverride.config("database.user", POSTGRES.getUsername()),
          ConfigOverride.config("database.password", POSTGRES.getPassword()),
          ConfigOverride.config("database.validationQuery", POSTGRES.getTestQueryString()),
          ConfigOverride.config("googleStore.endpoint", WIRE_MOCK_URL),
          ConfigOverride.config("services.ontologyURL", WIRE_MOCK_URL),
          ConfigOverride.config("services.samUrl", WIRE_MOCK_URL),
          ConfigOverride.config("services.ecmUrl", WIRE_MOCK_URL),
          ConfigOverride.config("mailConfiguration.sendGridStatusUrl", WIRE_MOCK_URL),
          ConfigOverride.config("oidcConfiguration.authorityEndpoint", WIRE_MOCK_URL));

  /**
   * Guards the one-time database seed so it executes only on the first {@code @BeforeAll}
   * invocation across all concrete subclasses in the same JVM, avoiding redundant JDBI setup and
   * keeping the seed truly "once per test plan".
   */
  private static final AtomicBoolean SEEDED = new AtomicBoolean(false);

  // Note: never close the client returned here — the extension manages its lifetime.
  protected static Client getClient() {
    return APPLICATION.client();
  }

  protected static String serviceUrl(String path) {
    String normalizedPath = path.startsWith("/") ? path : "/" + path;
    return "http://localhost:%d%s".formatted(APPLICATION.getLocalPort(), normalizedPath);
  }

  /**
   * Seeds the database once per JVM run via typed DAO calls.
   *
   * <p>{@link DropwizardExtensionsSupport} implements {@code BeforeAllCallback}, which JUnit 5
   * calls before {@code @BeforeAll} methods, so the application and its database are fully started
   * when this method executes. A static {@link AtomicBoolean} guard ensures the expensive JDBI
   * setup and seed inserts are performed only on the first invocation, even though
   * {@code @BeforeAll} fires once per concrete subclass.
   *
   * <p>Every insert operation is idempotent: rows are skipped when they already exist.
   */
  @BeforeAll
  static void seedDatabase() {
    if (!SEEDED.compareAndSet(false, true)) {
      return;
    }

    ConsentConfiguration config = APPLICATION.getConfiguration();
    Environment environment = APPLICATION.getEnvironment();

    // Build a dedicated JDBI instance for seeding, using the same config/plugins as DAOTestHelper.
    Jdbi jdbi = new JdbiFactory().build(environment, config.getDataSourceFactory(), "seed");
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.installPlugin(new Gson2Plugin());
    jdbi.installPlugin(new GuavaPlugin());
    jdbi.getConfig().get(Gson2Config.class).setGson(GsonUtil.buildGson());

    UserDAO userDAO = jdbi.onDemand(UserDAO.class);
    UserRoleDAO userRoleDAO = jdbi.onDemand(UserRoleDAO.class);
    InstitutionDAO institutionDAO = jdbi.onDemand(InstitutionDAO.class);
    DacDAO dacDAO = jdbi.onDemand(DacDAO.class);

    seedUsers(userDAO);
    int adminId = userDAO.findUserByEmail("ci-admin@example.com").getUserId();
    seedInstitution(institutionDAO, userDAO, adminId);
    seedNonDacRoles(userDAO, userRoleDAO);
    int dacId = seedDac(dacDAO, adminId);
    seedDacMembers(dacDAO, userDAO, userRoleDAO, dacId, adminId);
  }

  @AfterAll
  static void resetWireMock() {
    WIRE_MOCK.resetAll();
  }

  // -------------------------------------------------------------------------
  // Section 1 – Users
  // -------------------------------------------------------------------------

  /** Canonical synthetic users seeded into the CI database before any tests run. */
  public record CiUser(String email, String displayName) {}

  protected static final List<CiUser> CI_USERS =
      List.of(
          new CiUser("ci-admin@example.com", "CI Admin"),
          new CiUser("ci-signing-official@example.com", "CI Signing Official"),
          new CiUser("ci-it-director@example.com", "CI IT Director"),
          new CiUser("ci-data-submitter@example.com", "CI Data Submitter"),
          new CiUser("ci-researcher@example.com", "CI Researcher"),
          new CiUser("ci-chair@example.com", "CI DAC Chair"),
          new CiUser("ci-member@example.com", "CI DAC Member"));

  private static void seedUsers(UserDAO userDAO) {
    CI_USERS.forEach(
        u -> {
          if (userDAO.findUserByEmail(u.email()) == null) {
            userDAO.insertUser(u.email(), u.displayName(), null);
          }
        });
  }

  // -------------------------------------------------------------------------
  // Section 2 – Institution
  // -------------------------------------------------------------------------

  private static void seedInstitution(InstitutionDAO institutionDAO, UserDAO userDAO, int adminId) {
    List<Institution> existing = institutionDAO.findInstitutionsByName("CI Test Institution");
    int institutionId =
        existing.isEmpty()
            ? institutionDAO.insertInstitution(
                "CI Test Institution",
                "CI IT Director",
                "ci-it-director@example.com",
                null,
                null,
                null,
                null,
                null,
                null,
                adminId)
            : existing.getFirst().getId();

    // Link researcher and signing official to the institution if not already set.
    for (String email : List.of("ci-researcher@example.com", "ci-signing-official@example.com")) {
      User user = userDAO.findUserByEmail(email);
      if (user.getInstitutionId() == null) {
        userDAO.updateInstitutionId(user.getUserId(), institutionId);
      }
    }
  }

  // -------------------------------------------------------------------------
  // Section 3 – Non-DAC user roles
  // -------------------------------------------------------------------------

  private static void seedNonDacRoles(UserDAO userDAO, UserRoleDAO userRoleDAO) {
    record RoleAssignment(String roleName, String userEmail) {}
    List.of(
            new RoleAssignment("Admin", "ci-admin@example.com"),
            new RoleAssignment("SigningOfficial", "ci-signing-official@example.com"),
            new RoleAssignment("ITDirector", "ci-it-director@example.com"),
            new RoleAssignment("DataSubmitter", "ci-data-submitter@example.com"),
            new RoleAssignment("Researcher", "ci-researcher@example.com"))
        .forEach(
            ra -> {
              int roleId = userRoleDAO.findRoleIdByName(ra.roleName());
              int userId = userDAO.findUserByEmail(ra.userEmail()).getUserId();
              if (userRoleDAO.findRoleByUserIdAndRoleId(userId, roleId) == null) {
                userRoleDAO.insertSingleUserRole(roleId, userId);
              }
            });
  }

  // -------------------------------------------------------------------------
  // Section 4 – DAC (CREATE audit written atomically by createDac)
  // -------------------------------------------------------------------------

  private static int seedDac(DacDAO dacDAO, int adminId) {
    return dacDAO.findAll().stream()
        .filter(d -> "CI Test DAC".equals(d.getName()))
        .findFirst()
        .map(Dac::getDacId)
        .orElseGet(
            () -> dacDAO.createDac("CI Test DAC", "Test DAC for CI integration tests", adminId));
  }

  // -------------------------------------------------------------------------
  // Section 5 – DAC member assignments (ADD audit written atomically by addDacMember)
  // -------------------------------------------------------------------------

  private static void seedDacMembers(
      DacDAO dacDAO, UserDAO userDAO, UserRoleDAO userRoleDAO, int dacId, int adminId) {
    Set<Integer> presentMemberIds =
        dacDAO.findMembersByDacId(dacId).stream().map(User::getUserId).collect(Collectors.toSet());

    record DacMember(String roleName, String userEmail) {}
    List.of(
            new DacMember(UserRoles.CHAIRPERSON.getRoleName(), "ci-chair@example.com"),
            new DacMember(UserRoles.MEMBER.getRoleName(), "ci-member@example.com"))
        .forEach(
            dm -> {
              int roleId = userRoleDAO.findRoleIdByName(dm.roleName());
              int userId = userDAO.findUserByEmail(dm.userEmail()).getUserId();
              if (!presentMemberIds.contains(userId)) {
                dacDAO.addDacMember(roleId, userId, dacId, adminId);
              }
            });
  }
}
