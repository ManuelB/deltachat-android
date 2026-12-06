package org.thoughtcrime.securesms.keys;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class PassportMrzTest {
  // specimen of ICAO Doc 9303
  private static final String LINE1 = "P<UTOERIKSSON<<ANNA<MARIA<<<<<<<<<<<<<<<<<<<";
  private static final String LINE2 = "L898902C36UTO7408122F1204159ZE184226B<<<<<10";

  private static void assertSpecimen(PassportAccessKey key) {
    assertNotNull(key);
    assertEquals("L898902C3", key.documentNumber);
    assertEquals("740812", key.dateOfBirth);
    assertEquals("120415", key.dateOfExpiry);
  }

  @Test
  public void testCheckDigit() {
    assertEquals(6, PassportMrz.checkDigit("L898902C3"));
    assertEquals(2, PassportMrz.checkDigit("740812"));
    assertEquals(9, PassportMrz.checkDigit("120415"));
    assertEquals(1, PassportMrz.checkDigit("ZE184226B<<<<<"));
    assertEquals(0, PassportMrz.checkDigit(""));
  }

  @Test
  public void testFind() {
    assertSpecimen(PassportMrz.findAccessKey(LINE1 + "\n" + LINE2));
    assertSpecimen(PassportMrz.findAccessKey("PASSPORT\nUtopia\n" + LINE1 + "\r\n" + LINE2 + "\n"));
    // the whole page is not needed
    assertSpecimen(PassportMrz.findAccessKey(LINE2.substring(0, 28)));
  }

  @Test
  public void testRecognitionErrors() {
    // spaces, lower case and fillers recognised as guillemets
    assertSpecimen(PassportMrz.findAccessKey("l898902c3 6uto 7408122f 1204159ze184226b««<10"));
    // letters instead of digits in the dates and the check digits
    assertSpecimen(PassportMrz.findAccessKey("L898902C36UTO74O8I22FI2O4IS9ZE184226B<<<<<10"));
    // the digit 0 of the number recognised as the letter O
    assertSpecimen(PassportMrz.findAccessKey("L8989O2C36UTO7408122F1204159ZE184226B<<<<<10"));
    // rubbish in front of the line
    assertSpecimen(PassportMrz.findAccessKey("K<" + LINE2));
  }

  @Test
  public void testShortNumber() {
    // numbers with less than 9 characters are filled up
    String number = "AB1234<<<";
    String line =
        number
            + PassportMrz.checkDigit(number)
            + "D<<"
            + "640812"
            + PassportMrz.checkDigit("640812")
            + "F"
            + "311031"
            + PassportMrz.checkDigit("311031")
            + "<<<";
    PassportAccessKey key = PassportMrz.findAccessKey(line);
    assertNotNull(key);
    assertEquals("AB1234", key.documentNumber);
    assertEquals("640812", key.dateOfBirth);
    assertEquals("311031", key.dateOfExpiry);
  }

  @Test
  public void testRejected() {
    assertNull(PassportMrz.findAccessKey(null));
    assertNull(PassportMrz.findAccessKey(""));
    assertNull(PassportMrz.findAccessKey(LINE1));
    // one wrong character in each of the checked fields
    assertNull(PassportMrz.findAccessKey("L898902C46UTO7408122F1204159ZE184226B<<<<<10"));
    assertNull(PassportMrz.findAccessKey("L898902C36UTO7408132F1204159ZE184226B<<<<<10"));
    assertNull(PassportMrz.findAccessKey("L898902C36UTO7408122F1204169ZE184226B<<<<<10"));
    // cut off
    assertNull(PassportMrz.findAccessKey(LINE2.substring(0, 27)));
  }
}
