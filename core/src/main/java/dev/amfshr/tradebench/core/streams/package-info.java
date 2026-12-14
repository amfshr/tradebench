/** The stream contract (D41, D42; E10-T3) — what a stream is and the rules every stream keeps — shared by whoever
 * saves streams ({@code control-service}, E9-T8) and whoever runs them (the collector), so the two can never disagree.
 * The per-user stream quota is not here: it is {@code control-service}'s policy, not a fact about the broker (D41). */
@NullMarked
package dev.amfshr.tradebench.core.streams;

import org.jspecify.annotations.NullMarked;
