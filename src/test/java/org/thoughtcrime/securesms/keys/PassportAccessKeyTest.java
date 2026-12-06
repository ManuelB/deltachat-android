package org.thoughtcrime.securesms.keys;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.jmrtd.BACKey;
import org.junit.Test;

public class PassportAccessKeyTest {
  @Test
  public void testDocumentNumber() {
    assertEquals("L898902C3", PassportAccessKey.normalizeDocumentNumber("L898902C3"));
    assertEquals("L898902C3", PassportAccessKey.normalizeDocumentNumber(" l898 902c3 "));
    assertEquals("C01X00T47", PassportAccessKey.normalizeDocumentNumber("C01X00T47<"));
    assertEquals("AB1234", PassportAccessKey.normalizeDocumentNumber("ab-1234"));
    assertNull(PassportAccessKey.normalizeDocumentNumber(null));
    assertNull(PassportAccessKey.normalizeDocumentNumber(""));
    assertNull(PassportAccessKey.normalizeDocumentNumber("   "));
    assertNull(PassportAccessKey.normalizeDocumentNumber("L898902C36")); // 10 characters
    assertNull(PassportAccessKey.normalizeDocumentNumber("L8989Ä2C3"));
    assertNull(PassportAccessKey.normalizeDocumentNumber("L898/02C3"));
  }

  @Test
  public void testDates() {
    assertEquals("740812", PassportAccessKey.formatDate(1974, 8, 12));
    assertEquals("000101", PassportAccessKey.formatDate(2000, 1, 1));
    assertEquals("311231", PassportAccessKey.formatDate(2031, 12, 31));
  }

  @Test
  public void testCreate() {
    // specimen of ICAO Doc 9303
    PassportAccessKey key = PassportAccessKey.create("l898902c3", "740812", "120415");
    assertNotNull(key);
    assertEquals("L898902C3", key.documentNumber);
    assertEquals("740812", key.dateOfBirth);
    assertEquals("120415", key.dateOfExpiry);

    assertNull(PassportAccessKey.create("", "740812", "120415"));
    assertNull(PassportAccessKey.create("L898902C3", null, "120415"));
    assertNull(PassportAccessKey.create("L898902C3", "741312", "120415"));
    assertNull(PassportAccessKey.create("L898902C3", "740800", "120415"));
    assertNull(PassportAccessKey.create("L898902C3", "740812", "1204"));
    assertNull(PassportAccessKey.create("L898902C3", "740812", "12o415"));
  }

  /** The library that talks to the chip accepts the key as it is created here. */
  @Test
  public void testAcceptedByJmrtd() {
    PassportAccessKey key = PassportAccessKey.create("L898902C3", "740812", "120415");
    assertNotNull(key);
    BACKey bacKey = new BACKey(key.documentNumber, key.dateOfBirth, key.dateOfExpiry);
    assertEquals("L898902C3", bacKey.getDocumentNumber());
    assertEquals("740812", bacKey.getDateOfBirth());
    assertEquals("120415", bacKey.getDateOfExpiry());
  }
}
