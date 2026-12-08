package org.thoughtcrime.securesms.notifications;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NotificationCenterTest {
  @Test
  public void classicEmailsAreSilentByDefault() {
    // encrypted chat messages always notify
    assertTrue(NotificationCenter.shouldNotify(false, true, false, false));
    // classic emails only if the user wants it
    assertFalse(NotificationCenter.shouldNotify(false, false, false, false));
    assertTrue(NotificationCenter.shouldNotify(true, false, false, false));
    // messages of the app itself are never encrypted
    assertTrue(NotificationCenter.shouldNotify(false, false, true, false));
    assertTrue(NotificationCenter.shouldNotify(false, false, false, true));
  }
}
