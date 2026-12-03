package org.broadinstitute.consent.http.models;

import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;

/**
 * Who is searching, resolved once per request from the signed-in user. It records the user's
 * identity, roles, DACs and institution, and makes no access decision: the search scopes and
 * visibility rules read it.
 *
 * @param userId The user's id
 * @param email The user's email, as stored
 * @param roles The user's roles. A role id that consent does not know is left out.
 * @param dacIds Each DAC in which the user is a Chairperson or a Member
 * @param chairDacIds Each DAC in which the user is a Chairperson
 * @param institutionId The user's institution, or null when the user has none
 */
public record SearchCaller(
    Integer userId,
    String email,
    Set<UserRoles> roles,
    Set<Integer> dacIds,
    Set<Integer> chairDacIds,
    Integer institutionId) {

  public SearchCaller {
    Objects.requireNonNull(userId, "userId");
    roles = Set.copyOf(roles);
    dacIds = Set.copyOf(dacIds);
    chairDacIds = Set.copyOf(chairDacIds);
    if (!dacIds.containsAll(chairDacIds)) {
      throw new IllegalArgumentException("Each chaired DAC must be one of the DACs");
    }
    if (!chairDacIds.isEmpty() && !roles.contains(UserRoles.CHAIRPERSON)) {
      throw new IllegalArgumentException("Only a Chairperson chairs a DAC");
    }
    if (!dacIds.isEmpty()
        && !roles.contains(UserRoles.CHAIRPERSON)
        && !roles.contains(UserRoles.MEMBER)) {
      throw new IllegalArgumentException("Only a Chairperson or Member has a DAC");
    }
  }

  /** The caller context of a user loaded with their roles, as {@code findUserByEmail} loads one. */
  public static SearchCaller of(User user) {
    Set<UserRoles> roles = EnumSet.noneOf(UserRoles.class);
    Set<Integer> dacIds = new HashSet<>();
    Set<Integer> chairDacIds = new HashSet<>();
    List<UserRole> userRoles = Objects.requireNonNullElse(user.getRoles(), List.of());
    for (UserRole userRole : userRoles) {
      UserRoles role = userRole == null ? null : UserRoles.getUserRoleFromId(userRole.getRoleId());
      if (role == null) {
        continue;
      }
      roles.add(role);
      Integer dacId = userRole.getDacId();
      if (dacId != null && (role == UserRoles.CHAIRPERSON || role == UserRoles.MEMBER)) {
        dacIds.add(dacId);
        if (role == UserRoles.CHAIRPERSON) {
          chairDacIds.add(dacId);
        }
      }
    }
    return new SearchCaller(
        user.getUserId(), user.getEmail(), roles, dacIds, chairDacIds, user.getInstitutionId());
  }
}
