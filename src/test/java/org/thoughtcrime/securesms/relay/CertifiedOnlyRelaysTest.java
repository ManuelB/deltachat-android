package org.thoughtcrime.securesms.relay;

import static org.junit.Assert.assertEquals;

import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public class CertifiedOnlyRelaysTest {
  @Test
  public void parse() {
    assertEquals(Collections.emptyList(), CertifiedOnlyRelays.parse(null));
    assertEquals(Collections.emptyList(), CertifiedOnlyRelays.parse("  "));
    assertEquals(
        Arrays.asList("a@example.org", "b@example.org"),
        CertifiedOnlyRelays.parse(" A@example.org  b@example.org a@EXAMPLE.org "));
  }

  @Test
  public void addAndRemove() {
    assertEquals("a@example.org", CertifiedOnlyRelays.with(null, "A@Example.org ", true));
    assertEquals(
        "a@example.org b@example.org",
        CertifiedOnlyRelays.with("a@example.org", "b@example.org", true));
    assertEquals(
        "b@example.org a@example.org",
        CertifiedOnlyRelays.with("a@example.org b@example.org", "A@example.org", true));
    assertEquals(
        "b@example.org",
        CertifiedOnlyRelays.with("a@example.org b@example.org", "A@example.org", false));
    assertEquals("", CertifiedOnlyRelays.with("a@example.org", "a@example.org", false));
    assertEquals(
        "a@example.org", CertifiedOnlyRelays.with("a@example.org", "c@example.org", false));
  }
}
