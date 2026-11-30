/// FIFO for live reading-agent transactions and full database restores within
/// this isolate. Resolve the database handle inside the queued operation.
abstract final class ProfileRestoreGate {
  static Future<void> _tail = Future<void>.value();

  static Future<T> run<T>(Future<T> Function() operation) {
    final result = _tail.then((_) => operation());
    // Propagate failure to this caller while allowing the next operation to run.
    _tail = result.then<void>((_) {}, onError: (Object _, StackTrace __) {});
    return result;
  }
}
