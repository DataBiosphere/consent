package org.broadinstitute.consent.http.service.search.parity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import org.broadinstitute.consent.http.enumeration.UserRoles;
import org.broadinstitute.consent.http.models.SearchCaller;
import org.broadinstitute.consent.http.service.search.parity.SearchPairCatalog.Pair;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

class SyntheticCallerTest {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  private static JsonNode json(String text) throws IOException {
    return MAPPER.readTree(text);
  }

  @Test
  void noUserIdGivesZero() throws IOException {
    SearchCaller caller = SyntheticCaller.of(json("{\"roles\": [\"RESEARCHER\"]}"));
    assertEquals(0, caller.userId());
    assertNull(caller.email());
    assertEquals(Set.of(UserRoles.RESEARCHER), caller.roles());
    assertNull(caller.institutionId());
  }

  @Test
  void aDacThatNoRoleGivesIsRefused() throws IOException {
    // user() could not give DAC 8 back: a Chairperson has only the DACs that they chair.
    JsonNode chair =
        json("{\"roles\":[\"CHAIRPERSON\"],\"userId\":1,\"dacIds\":[3,8],\"chairDacIds\":[3]}");
    JsonNode researcher = json("{\"roles\":[\"RESEARCHER\"],\"userId\":1,\"dacIds\":[3]}");

    assertThrows(IllegalArgumentException.class, () -> SyntheticCaller.of(chair));
    assertThrows(IllegalArgumentException.class, () -> SyntheticCaller.of(researcher));
    assertEquals(
        Set.of(3),
        SyntheticCaller.of(
                json(
                    "{\"roles\":[\"CHAIRPERSON\"],\"userId\":1,\"dacIds\":[3],\"chairDacIds\":[3]}"))
            .dacIds());
  }

  @Test
  void chairGetsChairAndDacIds() throws IOException {
    SearchCaller caller =
        SyntheticCaller.of(
            json(
                "{\"roles\": [\"CHAIRPERSON\"], \"userId\": 31, \"dacIds\": [3, 8],"
                    + " \"chairDacIds\": [3, 8], \"email\": \"a@example.org\","
                    + " \"institutionId\": 7}"));
    assertEquals(31, caller.userId());
    assertEquals("a@example.org", caller.email());
    assertEquals(Set.of(3, 8), caller.dacIds());
    assertEquals(Set.of(3, 8), caller.chairDacIds());
    assertEquals(7, caller.institutionId());
  }

  static List<Pair> pairs() throws IOException {
    return SearchPairCatalog.pairs().stream().filter(p -> p.node().get("user") != null).toList();
  }

  @ParameterizedTest
  @MethodSource("pairs")
  void userRoundTripsThroughSearchCallerOf(Pair pair) {
    JsonNode u = pair.node().get("user");
    assertEquals(SyntheticCaller.of(u), SearchCaller.of(SyntheticCaller.user(u)));
  }
}
