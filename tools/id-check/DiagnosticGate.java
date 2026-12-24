/** Reject inconclusive measurements. Positive results do not authorize any send. */
final class DiagnosticGate {
  static boolean quality(int valid, int agreeing, int strong) {
    return valid == 6 && agreeing == 6 && strong == 6;
  }

  static boolean uniqueCandidate(int hits, int uncertain, int rows, int clear) {
    return hits == 1 && uncertain == 0 && rows > 0 && clear == rows;
  }
}
