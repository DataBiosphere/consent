package org.broadinstitute.consent.http.db;

import static org.broadinstitute.consent.http.ConsentModule.DB_ENV;

import io.dropwizard.core.setup.Environment;
import io.dropwizard.jdbi3.JdbiFactory;
import io.dropwizard.testing.ConfigOverride;
import io.dropwizard.testing.DropwizardTestSupport;
import io.dropwizard.testing.ResourceHelpers;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import org.apache.commons.lang3.RandomStringUtils;
import org.broadinstitute.consent.http.AbstractTestHelper;
import org.broadinstitute.consent.http.ConsentApplication;
import org.broadinstitute.consent.http.configurations.ConsentConfiguration;
import org.broadinstitute.consent.http.enumeration.OrganizationType;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.DataAccessRequest;
import org.broadinstitute.consent.http.models.DataAccessRequestData;
import org.broadinstitute.consent.http.models.Institution;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.service.dao.VoteServiceDAO;
import org.broadinstitute.consent.http.service.ontology.OntologyDAO;
import org.broadinstitute.consent.http.util.gson.GsonUtil;
import org.jdbi.v3.core.Jdbi;
import org.jdbi.v3.gson2.Gson2Config;
import org.jdbi.v3.gson2.Gson2Plugin;
import org.jdbi.v3.guava.GuavaPlugin;
import org.jdbi.v3.sqlobject.SqlObjectPlugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.function.Executable;
import org.junit.platform.launcher.TestExecutionListener;
import org.junit.platform.launcher.TestPlan;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.postgresql.PostgreSQLContainer;

public class DAOTestHelper extends AbstractTestHelper implements TestExecutionListener {

  public static final String POSTGRES_IMAGE = "postgres:18.7-alpine";
  public static final String EMPTY_JSON_DOCUMENT = "{}";
  private static final int maxConnections = 100;
  private static final ConfigOverride maxConnectionsOverride =
      ConfigOverride.config("database.maxSize", String.valueOf(maxConnections));
  protected static Jdbi jdbi;
  protected static CounterDAO counterDAO;
  protected static DacDAO dacDAO;
  protected static DaaDAO daaDAO;
  protected static UserDAO userDAO;
  protected static DatasetAuthorizationReaderDAO datasetAuthorizationReaderDAO;
  protected static DatasetDAO datasetDAO;
  protected static ElectionDAO electionDAO;
  protected static UserRoleDAO userRoleDAO;
  protected static VoteDAO voteDAO;
  protected static StudyDAO studyDAO;
  protected static DataAccessRequestDAO dataAccessRequestDAO;
  protected static MatchDAO matchDAO;
  protected static MailMessageDAO mailMessageDAO;
  protected static UserPropertyDAO userPropertyDAO;
  protected static InstitutionDAO institutionDAO;
  protected static LibraryCardDAO libraryCardDAO;
  protected static DarCollectionDAO darCollectionDAO;
  protected static DarCollectionSummaryDAO darCollectionSummaryDAO;
  protected static FileStorageObjectDAO fileStorageObjectDAO;
  protected static AcknowledgementDAO acknowledgementDAO;
  protected static DraftDAO draftDAO;
  protected static DACAutomationRuleDAO dacAutomationRuleDAO;
  protected static FeatureFlagDAO featureFlagDAO;
  protected static OntologyDAO ontologyDAO;
  protected static VoteServiceDAO voteServiceDAO;
  protected static UserRedactionAuditDAO userRedactionAuditDAO;
  private static DropwizardTestSupport<ConsentConfiguration> testApp;
  // This is a test-only DAO class where we manage the deletion
  // of all records between test runs.
  private static TestingDAO testingDAO;

  @SuppressWarnings("rawtypes")
  private static PostgreSQLContainer postgresContainer;

  @Override
  public void testPlanExecutionStarted(TestPlan testPlan) {
    // The tests that extend this class make the necessary assumption that the app will be started
    // and backed by a running database.  When we do not need the containers, we are also
    // indicating we do not need the application within this class, hence we can early return and
    // skip resource construction.
    // This became a necessary optimization because of command line generated output that could not
    // be properly handled by a CI/CD process. */
    try {
      if (enableTestContainers() && postgresContainer == null) {
        startUp();
      }
    } catch (Exception e) {
      throw new RuntimeException(e);
    }
  }

  public void startUp() throws Exception {
    // Start the database. The test database is thrown away, so durability is turned off for speed.
    postgresContainer =
        new PostgreSQLContainer(POSTGRES_IMAGE)
            .withCommand(
                "postgres -c max_connections="
                    + maxConnections
                    + " -c fsync=off -c synchronous_commit=off -c full_page_writes=off")
            .waitingFor(Wait.forListeningPorts());
    postgresContainer.start();
    ConfigOverride driverOverride =
        ConfigOverride.config("database.driverClass", postgresContainer.getDriverClassName());
    ConfigOverride urlOverride =
        ConfigOverride.config("database.url", postgresContainer.getJdbcUrl());
    ConfigOverride userOverride =
        ConfigOverride.config("database.user", postgresContainer.getUsername());
    ConfigOverride passwordOverride =
        ConfigOverride.config("database.password", postgresContainer.getPassword());
    ConfigOverride validationQueryOverride =
        ConfigOverride.config("database.validationQuery", postgresContainer.getTestQueryString());

    // Start the app
    testApp =
        new DropwizardTestSupport<>(
            ConsentApplication.class,
            ResourceHelpers.resourceFilePath("consent-config.yml"),
            driverOverride,
            urlOverride,
            userOverride,
            passwordOverride,
            validationQueryOverride,
            maxConnectionsOverride);
    testApp.before();

    // All DAO proxies are initialized eagerly. onDemand() is cheap (no connection acquired),
    // so initializing all 23 here is intentional — it keeps test setup uniform across all
    // subclasses.
    String dbiExtension = "_" + RandomStringUtils.secureStrong().nextAlphabetic(10);
    ConsentConfiguration configuration = testApp.getConfiguration();
    Environment environment = testApp.getEnvironment();
    jdbi =
        new JdbiFactory()
            .build(environment, configuration.getDataSourceFactory(), DB_ENV + dbiExtension);
    jdbi.installPlugin(new SqlObjectPlugin());
    jdbi.installPlugin(new Gson2Plugin());
    jdbi.installPlugin(new GuavaPlugin());
    jdbi.getConfig().get(Gson2Config.class).setGson(GsonUtil.buildGson());

    counterDAO = jdbi.onDemand(CounterDAO.class);
    dacDAO = jdbi.onDemand(DacDAO.class);
    daaDAO = jdbi.onDemand(DaaDAO.class);
    userDAO = jdbi.onDemand(UserDAO.class);
    datasetAuthorizationReaderDAO = jdbi.onDemand(DatasetAuthorizationReaderDAO.class);
    datasetDAO = jdbi.onDemand(DatasetDAO.class);
    electionDAO = jdbi.onDemand(ElectionDAO.class);
    userRoleDAO = jdbi.onDemand(UserRoleDAO.class);
    voteDAO = jdbi.onDemand(VoteDAO.class);
    studyDAO = jdbi.onDemand(StudyDAO.class);
    dataAccessRequestDAO = jdbi.onDemand(DataAccessRequestDAO.class);
    matchDAO = jdbi.onDemand(MatchDAO.class);
    mailMessageDAO = jdbi.onDemand(MailMessageDAO.class);
    userPropertyDAO = jdbi.onDemand(UserPropertyDAO.class);
    institutionDAO = jdbi.onDemand(InstitutionDAO.class);
    libraryCardDAO = jdbi.onDemand(LibraryCardDAO.class);
    darCollectionDAO = jdbi.onDemand(DarCollectionDAO.class);
    darCollectionSummaryDAO = jdbi.onDemand(DarCollectionSummaryDAO.class);
    fileStorageObjectDAO = jdbi.onDemand(FileStorageObjectDAO.class);
    acknowledgementDAO = jdbi.onDemand(AcknowledgementDAO.class);
    draftDAO = jdbi.onDemand(DraftDAO.class);
    dacAutomationRuleDAO = jdbi.onDemand(DACAutomationRuleDAO.class);
    featureFlagDAO = jdbi.onDemand(FeatureFlagDAO.class);
    ontologyDAO = jdbi.onDemand(OntologyDAO.class);
    userRedactionAuditDAO = jdbi.onDemand(UserRedactionAuditDAO.class);
    testingDAO = jdbi.onDemand(TestingDAO.class);
    voteServiceDAO = new VoteServiceDAO(jdbi);
  }

  @BeforeEach()
  void before() {
    testingDAO.truncateAllTables();
  }

  private static final AtomicInteger DAR_CODE_SEQUENCE = new AtomicInteger();

  /** dar_collection.dar_code is unique, so random codes can collide within a test. */
  protected static String uniqueDarCode() {
    return "DAR-" + DAR_CODE_SEQUENCE.incrementAndGet();
  }

  /*
    Utility methods in this class need to be complete from the perspective of the
    entity. When testing, if you need a specific modification to an object, call
    dao methods directly to do any manipulation.
  */

  /**
   * Creates a user with default role of Researcher and random user properties
   *
   * @return Created User
   */
  protected User createUser() {
    return createUserWithRole(UserRoles.RESEARCHER.getRoleId());
  }

  /**
   * This method creates a number of DARs under a DarCollection and only returns the last DAR
   * created.
   *
   * @return Last DataAccessRequest of a DarCollection
   */
  protected DataAccessRequest createDataAccessRequestV3() {
    User user = createUserWithInstitution();
    String darCode = uniqueDarCode();
    Integer collection_id = darCollectionDAO.insertDarCollection(darCode, user.getUserId());
    for (int i = 0; i < 4; i++) {
      createDataAccessRequest(user.getUserId(), collection_id);
    }
    return createDataAccessRequest(user.getUserId(), collection_id);
  }

  /**
   * Creates a new user, dataset, data access request, and dar collection
   *
   * @return Populated DataAccessRequest
   */
  private DataAccessRequest createDataAccessRequest(Integer userId, Integer collectionId) {
    DataAccessRequestData data = new DataAccessRequestData();
    data.setProjectTitle("Project Title: " + randomAlphabetic(50));
    data.setHmb(true);
    data.setMethods(false);
    String referenceId = UUID.randomUUID().toString();
    dataAccessRequestDAO.insertDataAccessRequest(
        collectionId, referenceId, userId, data, randomAlphabetic(10));
    return dataAccessRequestDAO.findByReferenceId(referenceId);
  }

  protected User createUserWithRoleInDac(Integer roleId, Integer dacId) {
    User user = createUserWithRole(roleId);
    dacDAO.addDacMember(roleId, user.getUserId(), dacId, user.getUserId());
    return user;
  }

  protected User createUserWithRole(Integer roleId) {
    return createUserWithRole(roleId, null);
  }

  protected User createUserWithRole(Integer roleId, Integer institutionId) {
    int i1 = randomInt(5, 10);
    int i2 = randomInt(5, 10);
    int i3 = randomInt(3, 5);
    String email = randomAlphabetic(i1) + "@" + randomAlphabetic(i2) + "." + randomAlphabetic(i3);
    Integer userId = userDAO.insertUser(email, "display name", institutionId);
    Map<String, Object> userData = new HashMap<>();
    userData.put("email", email);
    userDAO.updateData(userId, GsonUtil.getInstance().toJson(userData));
    userRoleDAO.insertSingleUserRole(roleId, userId);
    return userDAO.findUserById(userId);
  }

  protected User createUserWithInstitution() {
    User admin = createUserWithRole(UserRoles.ADMIN.getRoleId());
    Integer adminId = admin.getUserId();
    Integer institutionId =
        institutionDAO.insertInstitution(
            randomAlphabetic(20),
            "itDirectorName",
            "itDirectorEmail",
            randomAlphabetic(10),
            new Random().nextInt(),
            randomAlphabetic(10),
            randomAlphabetic(10),
            randomAlphabetic(10),
            OrganizationType.NON_PROFIT.getValue(),
            adminId);
    User user = createUserWithRole(UserRoles.SIGNINGOFFICIAL.getRoleId(), institutionId);
    return userDAO.findUserById(user.getUserId());
  }

  protected Institution getUserInstitution(User user) {
    return institutionDAO.findInstitutionById(user.getInstitutionId());
  }

  protected void updateVote(
      Boolean vote,
      String rationale,
      Date updateDate,
      Integer voteId,
      boolean reminder,
      Integer electionId,
      Date createDate,
      Boolean hasConcerns) {
    jdbi.useHandle(
        handle -> {
          String sql =
              """
              UPDATE vote
              SET vote = :vote, update_date = :updateDate, rationale = :rationale, reminder_sent = :reminderSent, create_date = :createDate, has_concerns = :hasConcerns
              WHERE vote_id = :voteId
          """;
          handle
              .createUpdate(sql)
              .bind("vote", vote)
              .bind("rationale", rationale)
              .bind("updateDate", updateDate)
              .bind("voteId", voteId)
              .bind("reminderSent", reminder)
              .bind("electionId", electionId)
              .bind("createDate", createDate)
              .bind("hasConcerns", hasConcerns)
              .execute();
        });
  }

  /** The alias that dataset_alias_seq gives the next dataset. */
  protected int nextDatasetAlias() {
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    """
                    SELECT CASE WHEN is_called THEN last_value + 1 ELSE last_value END
                    FROM dataset_alias_seq
                    """)
                .mapTo(Integer.class)
                .one());
  }

  protected int datasetAlias(Integer datasetId) {
    return datasetDAO.findDatasetById(datasetId).getAlias();
  }

  /** A study_model, study_workspace or study_biospecimen row, optionally retired. */
  protected Integer insertStudyAssetRow(String table, Integer studyId, boolean retired) {
    String idColumn = table.replace("study_", "") + "_id";
    return jdbi.withHandle(
        h ->
            h.createQuery(
                    "INSERT INTO %s (study_id, retired_date) VALUES (:studyId, %s) RETURNING %s"
                        .formatted(table, retired ? "now()" : "NULL", idColumn))
                .bind("studyId", studyId)
                .mapTo(Integer.class)
                .one());
  }

  protected int countAssetCatalogEntries() {
    return jdbi.withHandle(
        h -> h.createQuery("SELECT count(*) FROM asset_catalog").mapTo(Integer.class).one());
  }

  /** The statements in a changeset's {@code <sql>} blocks, XML entities decoded. */
  protected static List<String> sqlBlocks(String changesetXml) {
    return Pattern.compile("<sql>(.*?)</sql>", Pattern.DOTALL)
        .matcher(changesetXml)
        .results()
        .map(
            result ->
                result
                    .group(1)
                    .replace("&lt;", "<")
                    .replace("&gt;", ">")
                    .replace("&amp;", "&")
                    .trim())
        .toList();
  }

  protected void executeSql(String sql) {
    jdbi.useHandle(h -> h.execute(sql));
  }

  /**
   * Runs the action with dataset.alias typed numeric, as some deployed databases have it, although
   * the changesets declare bigint.
   */
  protected void withNumericDatasetAlias(Executable action) throws Throwable {
    executeSql("ALTER TABLE dataset ALTER COLUMN alias TYPE numeric");
    try {
      action.execute();
    } finally {
      executeSql("ALTER TABLE dataset ALTER COLUMN alias TYPE bigint");
    }
  }

  /** insertNewFile always writes NOW(), so set the create date that an ordering test needs. */
  protected void setFileCreateDate(Integer fileStorageObjectId, Instant createDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    "UPDATE file_storage_object SET create_date = :createDate WHERE file_storage_object_id = :id")
                .bind("createDate", createDate)
                .bind("id", fileStorageObjectId)
                .execute());
  }

  /** updateFileById always writes NOW(), so set the update date that an ordering test needs. */
  protected void setFileUpdateDate(Integer fileStorageObjectId, Instant updateDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    "UPDATE file_storage_object SET update_date = :updateDate WHERE file_storage_object_id = :id")
                .bind("updateDate", updateDate)
                .bind("id", fileStorageObjectId)
                .execute());
  }

  /**
   * insertDataset always writes NOW() to create_date and update_date, so set the dates that a
   * metrics or ordering test needs.
   */
  protected void setDatasetDates(Integer datasetId, Instant date) {
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    "UPDATE dataset SET create_date = :date, update_date = :date WHERE dataset_id = :id")
                .bind("date", date)
                .bind("id", datasetId)
                .execute());
  }

  /**
   * The DataAccessRequestDAO inserts write NOW() to every date, so set the dates that a test needs.
   * A null submission date makes the DAR a draft.
   */
  protected static void setDarDates(
      String referenceId, Date createDate, Date submissionDate, Date updateDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    """
                    UPDATE data_access_request
                    SET create_date = :createDate, submission_date = :submissionDate,
                        update_date = :updateDate
                    WHERE reference_id = :referenceId
                    """)
                .bind("createDate", createDate)
                .bind("submissionDate", submissionDate)
                .bind("updateDate", updateDate)
                .bind("referenceId", referenceId)
                .execute());
  }

  /** Set only the submission date of a DAR. A null submission date makes the DAR a draft. */
  protected static void setDarSubmissionDate(String referenceId, Date submissionDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate(
                    """
                    UPDATE data_access_request SET submission_date = :submissionDate
                    WHERE reference_id = :referenceId
                    """)
                .bind("submissionDate", submissionDate)
                .bind("referenceId", referenceId)
                .execute());
  }

  /** insertElection always writes NOW() to create_date, so set the date that a test needs. */
  protected void setElectionCreateDate(Integer electionId, Instant createDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate("UPDATE election SET create_date = :createDate WHERE election_id = :id")
                .bind("createDate", createDate)
                .bind("id", electionId)
                .execute());
  }

  /**
   * updateElectionById and archiveElectionByIds always write NOW() to last_update, so set the date
   * that a test needs.
   */
  protected void setElectionLastUpdate(Integer electionId, Instant lastUpdate) {
    jdbi.useHandle(
        h ->
            h.createUpdate("UPDATE election SET last_update = :lastUpdate WHERE election_id = :id")
                .bind("lastUpdate", lastUpdate)
                .bind("id", electionId)
                .execute());
  }

  /** insertStudy always writes NOW() to create_date, so set the date that a test needs. */
  protected void setStudyCreateDate(Integer studyId, Instant createDate) {
    jdbi.useHandle(
        h ->
            h.createUpdate("UPDATE study SET create_date = :createDate WHERE study_id = :id")
                .bind("createDate", createDate)
                .bind("id", studyId)
                .execute());
  }
}
