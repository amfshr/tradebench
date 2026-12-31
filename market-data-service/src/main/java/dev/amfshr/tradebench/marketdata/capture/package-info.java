/** Capture: wire updates turned into ticks and bars, buffered, written to Postgres by the pump, and their bar gaps
 * detected; the Postgres writer of the service's events and market status lives here too. */
@NullMarked
package dev.amfshr.tradebench.marketdata.capture;

import org.jspecify.annotations.NullMarked;
