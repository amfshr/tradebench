/** The launcher: one collector process a key, started, stopped and restarted on a crash from the keys the
 * streams name — level-triggered, as every reconcile is. It reads no database and calls no broker. */
@NullMarked
package dev.amfshr.tradebench.marketdata.launcher;

import org.jspecify.annotations.NullMarked;
