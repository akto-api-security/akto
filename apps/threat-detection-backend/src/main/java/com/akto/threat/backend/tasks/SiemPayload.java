package com.akto.threat.backend.tasks;

import java.util.function.Predicate;

/** Shortens the one field of a SIEM event that can grow without limit: the raw request and response. */
final class SiemPayload {

  private static final String TRUNCATED = "...[truncated]";

  private SiemPayload() {}

  /** The longest prefix of text, marked as truncated, that fits. fits may write the candidate into the event. */
  static String shorten(String text, Predicate<String> fits) {
    // escapes and non-ASCII make bytes != chars, so search rather than compute
    int lo = 0, hi = text.length();
    while (lo < hi) {
      int mid = (lo + hi + 1) >>> 1;
      if (fits.test(text.substring(0, mid) + TRUNCATED)) lo = mid; else hi = mid - 1;
    }
    if (lo > 0 && Character.isHighSurrogate(text.charAt(lo - 1))) lo--; // don't split an emoji or similar
    return text.substring(0, lo) + TRUNCATED;
  }
}
