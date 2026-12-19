package org.broadinstitute.consent.http.service.search.parity;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.models.User;
import org.broadinstitute.consent.http.models.UserRole;

/** The caller that a bound {@code user} node of the catalog stands for. */
public final class SyntheticCaller {

  private SyntheticCaller() {}

  /**
   * The caller of the node, with user id 0 and no email when the node has none.
   *
   * @throws IllegalArgumentException for a DAC in {@code dacIds} that no role of the node gives: a
   *     real user has a DAC only as a Member, or as the Chairperson of that DAC
   */
  public static SearchCaller of(JsonNode boundUser) {
    Set<UserRoles> roles = EnumSet.noneOf(UserRoles.class);
    boundUser.path("roles").forEach(r -> roles.add(UserRoles.valueOf(r.asText())));
    Set<Integer> dacIds = ints(boundUser.path("dacIds"));
    Set<Integer> chairDacIds = ints(boundUser.path("chairDacIds"));
    if (!roles.contains(UserRoles.MEMBER)
        && !(roles.contains(UserRoles.CHAIRPERSON) && chairDacIds.containsAll(dacIds))
        && !dacIds.isEmpty()) {
      throw new IllegalArgumentException(
          "A DAC in dacIds needs the Member role, or the Chairperson role for that DAC");
    }
    return new SearchCaller(
        boundUser.path("userId").asInt(0),
        boundUser.hasNonNull("email") ? boundUser.get("email").asText() : null,
        roles,
        dacIds,
        chairDacIds,
        boundUser.hasNonNull("institutionId") ? boundUser.get("institutionId").asInt() : null);
  }

  /**
   * An in-memory user with the same id, email and institution, and a role for each role and DAC,
   * which {@link SearchCaller#of(User)} reads back as {@link #of(JsonNode)}.
   */
  public static User user(JsonNode boundUser) {
    SearchCaller caller = of(boundUser);
    User user = new User();
    user.setUserId(caller.userId());
    user.setEmail(caller.email());
    user.setInstitutionId(caller.institutionId());
    List<UserRole> userRoles = new ArrayList<>();
    for (UserRoles role : caller.roles()) {
      Set<Integer> dacs = new HashSet<>();
      if (role == UserRoles.CHAIRPERSON) {
        dacs.addAll(caller.chairDacIds());
      } else if (role == UserRoles.MEMBER) {
        dacs.addAll(caller.dacIds());
        if (caller.roles().contains(UserRoles.CHAIRPERSON)) {
          dacs.removeAll(caller.chairDacIds());
          if (dacs.isEmpty()) {
            dacs.addAll(caller.dacIds());
          }
        }
      }
      if (dacs.isEmpty()) {
        userRoles.add(userRole(caller, role, null));
      }
      dacs.stream().sorted().forEach(dac -> userRoles.add(userRole(caller, role, dac)));
    }
    user.setRoles(userRoles);
    return user;
  }

  private static UserRole userRole(SearchCaller caller, UserRoles role, Integer dacId) {
    return new UserRole(null, caller.userId(), role.getRoleId(), role.getRoleName(), dacId);
  }

  private static Set<Integer> ints(JsonNode array) {
    Set<Integer> ints = new HashSet<>();
    array.forEach(n -> ints.add(n.asInt()));
    return ints;
  }
}
