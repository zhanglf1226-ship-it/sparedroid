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
    System.out.println("10 assertions passed");
  }
}
