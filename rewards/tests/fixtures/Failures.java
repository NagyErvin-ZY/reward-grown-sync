// One handler for each outcome of the loud_failures reward. The comment after each method gives the
// expected outcome and points. tests/test_failures.py reads these comments.
class Failures {
  void silentEmpty() { try { run(); } catch (IOException e) { } }                                  // silent 3
  void silentBroad() { try { run(); } catch (Exception e) { } }                                    // silent 4
  void silentComment() { try { run(); } catch (IOException e) { /* nothing to do */ } }            // silent 3
  void waived() { try { run(); } catch (IOException e) { /* reward:expected the pool already has it */ } }  // waived 1
  void observed() { try { run(); } catch (IOException e) { log.warn("failed", e); metrics.counter("failures").increment(); } }  // observed 0
  void logDebugOnly() { try { run(); } catch (IOException e) { log.debug("failed"); } }               // silent 3
  void logOnly() { try { run(); } catch (IOException e) { log.warn("failed", e); } }               // log_only 1
  void logDebugWithMetric() { try { run(); } catch (IOException e) { log.debug("failed", e); failureCounter.increment(); } }  // log_only 1
  void logNoException() { try { run(); } catch (IOException e) { log.warn("failed"); failureCounter.increment(); } }  // log_only 1
  void metricOnly() { try { run(); } catch (IOException e) { failureCounter.increment(); } }       // metric_only 1
  void rethrowKept() { try { run(); } catch (IOException e) { throw new UncheckedIOException(e); } }  // throw 0
  void rethrowSame() { try { run(); } catch (IOException e) { throw e; } }                         // throw 0
  void causeLost() { try { run(); } catch (IOException e) { throw new IllegalStateException("failed"); } }  // cause_lost 1
  void causeMessageOnly() { try { run(); } catch (IOException e) { throw new IllegalStateException(e.getMessage()); } }  // cause_lost 1
  void logAndThrow() { try { run(); } catch (IOException e) { log.error("failed", e); throw new UncheckedIOException(e); } }  // log_and_throw 1
  Object returnNull() { try { return load(); } catch (IOException e) { return null; } }            // silent_default 2
  Object returnNullBroad() { try { return load(); } catch (Exception e) { return null; } }         // silent_default 3
  Object returnEmpty() { try { return load(); } catch (IOException e) { return Optional.empty(); } }  // silent_default 2
  void handoff() { try { run(); } catch (IOException e) { future.completeExceptionally(e); } }      // handoff 0
  Response translate() { try { return call(); } catch (NotFoundException e) { return Response.status(404).build(); } }  // translate 0
  Response translateBroad() { try { return call(); } catch (Exception e) { return Response.status(500).build(); } }  // translate 1
  void interruptedSilent() { try { Thread.sleep(10); } catch (InterruptedException e) { } }        // silent 5
  void interruptedRestored() { try { Thread.sleep(10); } catch (InterruptedException e) { Thread.currentThread().interrupt(); } }  // interrupt 0
  void todo() { try { run(); } catch (IOException e) { /* TODO handle this */ } }                  // silent 4
  void stackTrace() { try { run(); } catch (IOException e) { e.printStackTrace(); } }              // stderr_only 2
  void skip() { for (String s : items) { try { run(s); } catch (IOException e) { continue; } } }   // silent_skip 2
  void exitBroad() { try { run(); } catch (Exception e) { System.exit(1); } }                      // exit 2
  void recover() { Object v; try { v = load(); } catch (IOException e) { v = null; } if (v == null) { fallback(); } }  // recover 0
  void retry() { int tries = 0; while (tries < 3) { try { run(); return; } catch (ConflictException e) { tries++; } } }  // recover 0
  void asyncNull() { future.exceptionally(t -> null); }                                            // silent_default 3
  void asyncLog() { future.exceptionally(t -> { log.warn("failed", t); return null; }); }          // log_only 1
  void asyncRef() { future.exceptionally(this::onFailure); }                                       // handoff 0
}
