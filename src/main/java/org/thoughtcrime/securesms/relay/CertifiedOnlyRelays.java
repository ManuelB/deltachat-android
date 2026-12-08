package org.thoughtcrime.securesms.relay;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import com.b44t.messenger.DcContext;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * The relays that only accept messages of proven senders.
 *
 * <p>The core drops a message received by such a relay unless it is signed by a key that is
 * certified with an eID or a passport. Messages of contacts the user knows already, of the
 * certifier sending back the certified key and copies of own messages are accepted as well. The
 * setting is the list of the addresses of these relays, separated by spaces.
 */
public final class CertifiedOnlyRelays {
  private static final String CONFIG = "certified_only_transports";

  private CertifiedOnlyRelays() {}

  /** Splits the setting into the addresses of the relays, in lower case. */
  static @NonNull List<String> parse(@Nullable String setting) {
    List<String> addrs = new ArrayList<>();
    if (setting != null) {
      for (String addr : setting.trim().split("\\s+")) {
        if (!addr.isEmpty() && !addrs.contains(addr.toLowerCase(Locale.ROOT))) {
          addrs.add(addr.toLowerCase(Locale.ROOT));
        }
      }
    }
    return addrs;
  }

  /** Returns the setting with the relay added or removed. */
  static @NonNull String with(@Nullable String setting, @NonNull String addr, boolean enabled) {
    List<String> addrs = parse(setting);
    String normalized = addr.trim().toLowerCase(Locale.ROOT);
    addrs.remove(normalized);
    if (enabled && !normalized.isEmpty()) {
      addrs.add(normalized);
    }
    StringBuilder result = new StringBuilder();
    for (String item : addrs) {
      if (result.length() > 0) {
        result.append(' ');
      }
      result.append(item);
    }
    return result.toString();
  }

  public static boolean isEnabled(@NonNull DcContext dcContext, @NonNull String addr) {
    return parse(dcContext.getConfig(CONFIG)).contains(addr.trim().toLowerCase(Locale.ROOT));
  }

  public static void setEnabled(
      @NonNull DcContext dcContext, @NonNull String addr, boolean enabled) {
    String setting = with(dcContext.getConfig(CONFIG), addr, enabled);
    dcContext.setConfig(CONFIG, setting.isEmpty() ? null : setting);
  }
}
