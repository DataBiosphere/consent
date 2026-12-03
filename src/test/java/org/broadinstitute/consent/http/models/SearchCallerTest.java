package org.broadinstitute.consent.http.models;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class SearchCallerTest {

  private static User user(Integer institutionId, UserRole... roles) {
    User user = new User(7, "caller@example.org", "Caller", null);
    user.setInstitutionId(institutionId);
    user.setRoles(new ArrayList<>(List.of(roles)));
    return user;
  }

  private static UserRole role(UserRoles role, Integer dacId) {
    return new UserRole(null, 7, role.getRoleId(), role.getRoleName(), dacId);
  }

  @Test
  void testIdentityAndInstitution() {
    SearchCaller caller = SearchCaller.of(user(12, role(UserRoles.RESEARCHER, null)));

    assertEquals(7, caller.userId());
    assertEquals("caller@example.org", caller.email());
    assertEquals(12, caller.institutionId());
  }

  @Test
  void testUserWithoutAnInstitution() {
    SearchCaller caller = SearchCaller.of(user(null, role(UserRoles.RESEARCHER, null)));

    assertNull(caller.institutionId());
    assertEquals(Set.of(UserRoles.RESEARCHER), caller.roles());
  }

  @ParameterizedTest
  @EnumSource(
      value = UserRoles.class,
      names = {"CHAIRPERSON", "MEMBER"},
      mode = EnumSource.Mode.EXCLUDE)
  void testRoleWithoutADac(UserRoles role) {
    SearchCaller caller = SearchCaller.of(user(12, role(role, 3)));

    assertEquals(Set.of(role), caller.roles());
    assertEquals(Set.of(), caller.dacIds());
    assertEquals(Set.of(), caller.chairDacIds());
  }

  @Test
  void testMemberOfADac() {
    SearchCaller caller = SearchCaller.of(user(12, role(UserRoles.MEMBER, 3)));

    assertEquals(Set.of(UserRoles.MEMBER), caller.roles());
    assertEquals(Set.of(3), caller.dacIds());
    assertEquals(Set.of(), caller.chairDacIds());
  }

  @Test
  void testChairOfADac() {
    SearchCaller caller = SearchCaller.of(user(12, role(UserRoles.CHAIRPERSON, 3)));

    assertEquals(Set.of(UserRoles.CHAIRPERSON), caller.roles());
    assertEquals(Set.of(3), caller.dacIds());
    assertEquals(Set.of(3), caller.chairDacIds());
  }

  @Test
  void testUserInSeveralDacs() {
    SearchCaller caller =
        SearchCaller.of(
            user(
                12,
                role(UserRoles.CHAIRPERSON, 3),
                role(UserRoles.MEMBER, 4),
                role(UserRoles.MEMBER, 3),
                role(UserRoles.RESEARCHER, null)));

    assertEquals(
        Set.of(UserRoles.CHAIRPERSON, UserRoles.MEMBER, UserRoles.RESEARCHER), caller.roles());
    assertEquals(Set.of(3, 4), caller.dacIds());
    assertEquals(Set.of(3), caller.chairDacIds());
  }

  @Test
  void testDacRoleWithoutADacId() {
    SearchCaller caller = SearchCaller.of(user(12, role(UserRoles.CHAIRPERSON, null)));

    assertEquals(Set.of(UserRoles.CHAIRPERSON), caller.roles());
    assertEquals(Set.of(), caller.dacIds());
    assertEquals(Set.of(), caller.chairDacIds());
  }

  @Test
  void testUnknownRoleIdIsLeftOut() {
    UserRole unknown = new UserRole(null, 7, 999, "Unknown", 3);

    SearchCaller caller = SearchCaller.of(user(12, unknown, role(UserRoles.RESEARCHER, null)));

    assertEquals(Set.of(UserRoles.RESEARCHER), caller.roles());
    assertEquals(Set.of(), caller.dacIds());
    assertEquals(Set.of(), caller.chairDacIds());
  }

  @Test
  void testNullRoleIdIsLeftOut() {
    UserRole noId = new UserRole(null, 7, null, "Chairperson", 3);

    SearchCaller caller = SearchCaller.of(user(12, noId, role(UserRoles.RESEARCHER, null)));

    assertEquals(Set.of(UserRoles.RESEARCHER), caller.roles());
    assertEquals(Set.of(), caller.dacIds());
  }

  @Test
  void testNullRoleEntryIsLeftOut() {
    User user = user(12, role(UserRoles.RESEARCHER, null));
    user.getRoles().add(null);

    assertEquals(Set.of(UserRoles.RESEARCHER), SearchCaller.of(user).roles());
  }

  @Test
  void testUserWithoutRoles() {
    User user = new User(7, "caller@example.org", "Caller", null);
    user.setRoles(null);

    SearchCaller caller = SearchCaller.of(user);

    assertEquals(Set.of(), caller.roles());
    assertEquals(Set.of(), caller.dacIds());
    assertEquals(Set.of(), SearchCaller.of(user(12)).roles());
  }

  @Test
  void testSetsCannotBeChanged() {
    SearchCaller caller = SearchCaller.of(user(12, role(UserRoles.MEMBER, 3)));
    Set<UserRoles> roles = caller.roles();
    Set<Integer> dacIds = caller.dacIds();
    Set<Integer> chairDacIds = caller.chairDacIds();

    assertThrows(UnsupportedOperationException.class, roles::clear);
    assertThrows(UnsupportedOperationException.class, () -> dacIds.add(4));
    assertThrows(UnsupportedOperationException.class, () -> chairDacIds.add(4));
  }

  @Test
  void testTheConstructorCopiesItsSets() {
    Set<UserRoles> roles = new HashSet<>(Set.of(UserRoles.MEMBER));
    Set<Integer> dacIds = new HashSet<>(Set.of(3));

    SearchCaller caller = new SearchCaller(7, "caller@example.org", roles, dacIds, Set.of(), null);
    roles.add(UserRoles.ADMIN);
    dacIds.add(4);

    assertEquals(Set.of(UserRoles.MEMBER), caller.roles());
    assertEquals(Set.of(3), caller.dacIds());
  }

  @Test
  void testTheConstructorKeepsTheDacRules() {
    Set<UserRoles> researcher = Set.of(UserRoles.RESEARCHER);
    Set<UserRoles> member = Set.of(UserRoles.MEMBER);
    Set<UserRoles> chair = Set.of(UserRoles.CHAIRPERSON);
    Set<Integer> dac3 = Set.of(3);
    Set<Integer> none = Set.of();

    assertThrows(
        IllegalArgumentException.class,
        () -> new SearchCaller(7, null, researcher, dac3, none, null));
    assertThrows(
        IllegalArgumentException.class, () -> new SearchCaller(7, null, member, dac3, dac3, null));
    assertThrows(
        IllegalArgumentException.class, () -> new SearchCaller(7, null, chair, none, dac3, null));
  }

  @Test
  void testUserIdIsRequired() {
    User user = user(12, role(UserRoles.RESEARCHER, null));
    user.setUserId(null);

    NullPointerException e = assertThrows(NullPointerException.class, () -> SearchCaller.of(user));
    assertEquals("userId", e.getMessage());
  }
}
