public class DiagnosticGateTest {
  public static void main(String[] args) {
    assert DiagnosticGate.quality(6, 6, 6);
    assert !DiagnosticGate.quality(6, 6, 0);
    assert !DiagnosticGate.quality(6, 5, 6);
    assert !DiagnosticGate.quality(5, 5, 5);
    assert DiagnosticGate.uniqueCandidate(1, 0, 9, 9);
    assert !DiagnosticGate.uniqueCandidate(0, 0, 9, 6);
    assert !DiagnosticGate.uniqueCandidate(1, 0, 9, 6);
    assert !DiagnosticGate.uniqueCandidate(1, 1, 9, 9);
    assert !DiagnosticGate.uniqueCandidate(2, 0, 9, 9);
    assert !DiagnosticGate.uniqueCandidate(0, 0, 0, 0);
    DiagnosticGate.Score score = new DiagnosticGate.Score();
    assert score.minimum() == 0;
    assert score.step(2, .53f);
    assert !score.step(2, .98f);
    assert !score.step(0, .99f);
    assert score.minimum() == .98f;
    assert score.step(2, .71f);
    assert score.minimum() == .71f;
    assert score.step(4, .99f);
    assert score.minimum() == .71f;
    assert !score.step(0, Float.NaN);
    assert score.minimum() == 0;
    assert DiagnosticGate.sameRow(true, true, 6, .98f, .99f);
    assert !DiagnosticGate.sameRow(true, true, 0, .98f, .99f);
    assert !DiagnosticGate.sameRow(false, false, 6, .98f, .99f);
    assert !DiagnosticGate.sameRow(true, true, 5, .98f, .99f);
    assert !DiagnosticGate.sameRow(true, false, 6, .98f, .99f);
    assert !DiagnosticGate.sameRow(true, true, 6, .94f, .99f);
    String id = "Sample_10";
    assert DiagnosticGate.crossCheck(id, 6, id, 6, 6);
    assert !DiagnosticGate.crossCheck(id, 6, "sample_10", 6, 6);
    assert !DiagnosticGate.crossCheck(id, 6, "Sample_1O", 6, 6);
    assert !DiagnosticGate.crossCheck(id, 6, "Sample-10", 6, 6);
    assert !DiagnosticGate.crossCheck(id, 5, id, 6, 6);
    assert !DiagnosticGate.crossCheck(id, 6, id, 5, 6);
    assert !DiagnosticGate.crossCheck(id, 6, id, 6, 5);
    assert !DiagnosticGate.crossCheck(null, 6, null, 6, 6);
    assert !DiagnosticGate.crossCheck("123456", 6, "123456", 6, 6);
    System.out.println("36 assertions passed");
  }
}
