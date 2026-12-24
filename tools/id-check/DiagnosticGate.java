/** Reject inconclusive measurements. Positive results do not authorize any send. */
final class DiagnosticGate {
  static boolean quality(int valid, int agreeing, int strong) {
    return valid == 6 && agreeing == 6 && strong == 6;
  }

  static boolean validId(String value) {
    return value != null && value.matches("[a-zA-Z][a-zA-Z0-9_-]{5,31}");
  }

  // English scores the ID; require all six Chinese readings to corroborate it.
  // Do not fold case, normalize punctuation or repair visually similar characters.
  static boolean crossCheck(String chinese, int zhAgree, String english, int enAgree, int strong) {
    return validId(chinese) && chinese.equals(english)
        && zhAgree == 6 && enAgree == 6 && strong == 6;
  }

  // CTC merges adjacent identical labels. Score each emitted symbol by
  // its strongest frame, then retain the weakest symbol in the string.
  static final class Score {
    private int previous;
    private float peak;
    private float weakest = 1;
    private boolean emitted;

    boolean step(int symbol, float probability) {
      if (!Float.isFinite(probability) || probability < 0 || probability > 1) weakest = 0;
      if (symbol == previous) {
        if (symbol != 0) peak = Math.max(peak, probability);
        return false;
      }
      if (previous != 0) weakest = Math.min(weakest, peak);
      previous = symbol;
      peak = probability;
      if (symbol == 0) return false;
      emitted = true;
      return true;
    }

    float minimum() {
      if (!emitted) return 0;
      return previous == 0 ? weakest : Math.min(weakest, peak);
    }
  }

  static boolean sameRow(boolean primary, boolean secondary, int votes, float a, float b) {
    return primary && secondary && votes == 6 && a >= .95f && b >= .95f;
  }

  static boolean uniqueCandidate(int hits, int uncertain, int rows, int clear) {
    return hits == 1 && uncertain == 0 && rows > 0 && clear == rows;
  }
}
