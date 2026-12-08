package org.thoughtcrime.securesms.contacts.avatars;

import android.content.Context;
import android.graphics.drawable.Drawable;
import androidx.annotation.NonNull;
import androidx.appcompat.content.res.AppCompatResources;
import com.amulyakhare.textdrawable.TextDrawable;
import java.util.regex.Pattern;
import org.thoughtcrime.securesms.R;

public class GeneratedContactPhoto implements FallbackContactPhoto {

  private static final Pattern PATTERN = Pattern.compile("[^\\p{L}\\p{Nd}\\p{P}\\p{S}]+");

  private final String name;

  public GeneratedContactPhoto(@NonNull String name) {
    this.name = name;
  }

  @Override
  public Drawable asDrawable(Context context, int color) {
    return asDrawable(context, color, true);
  }

  public Drawable asDrawable(Context context, int color, boolean roundShape) {
    int targetSize =
        context.getResources().getDimensionPixelSize(R.dimen.contact_photo_target_size);

    // eid.chat design: avatars without a picture use one of three pairs of colors.
    // The color of the contact only decides which one, so that a contact keeps its look.
    int[] pair = AVATAR_COLORS[avatarColorIndex(color)];
    String initials = getInitials(name);

    TextDrawable.IShapeBuilder builder =
        TextDrawable.builder()
            .beginConfig()
            .width(targetSize)
            .height(targetSize)
            .textColor(pair[1])
            .fontSize(targetSize * (initials.length() > 2 ? 30 : 36) / 100)
            .bold()
            .toUpperCase()
            .endConfig();
    return roundShape
        ? builder.buildRound(initials, pair[0])
        : builder.buildRect(initials, pair[0]);
  }

  /** Background and text color of the avatars: light violet, dark violet and light yellow. */
  private static final int[][] AVATAR_COLORS = {
    {0xFFEBE3FC, 0xFF350791},
    {0xFF100030, 0xFFFFFFFF},
    {0xFFFCF7CE, 0xFF100030},
  };

  static int avatarColorIndex(int color) {
    int rgb = color & 0x00FFFFFF;
    return (rgb ^ (rgb >>> 8) ^ (rgb >>> 16)) % AVATAR_COLORS.length;
  }

  /**
   * Returns the first letters of the first and of the last word of the name, e.g. "AE" for "Anna
   * Eriksson", or the first character if the name is a single word.
   */
  static String getInitials(String name) {
    String[] words = PATTERN.split(name.trim());
    StringBuilder initials = new StringBuilder();
    for (String word : words) {
      if (word.isEmpty()) continue;
      int first = word.codePointAt(0);
      if (initials.length() == 0) {
        initials.appendCodePoint(first);
      } else if (Character.isLetterOrDigit(first)) {
        // the last suitable word wins
        initials.setLength(initials.offsetByCodePoints(0, 1));
        initials.appendCodePoint(first);
      }
    }
    return initials.length() == 0 ? "#" : initials.toString();
  }

  @Override
  public Drawable asCallCard(Context context) {
    return AppCompatResources.getDrawable(context, R.drawable.ic_person_large);
  }
}
