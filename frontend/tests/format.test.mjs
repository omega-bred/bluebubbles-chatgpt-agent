import assert from "node:assert/strict";
import { test } from "node:test";

import {
  formatCount,
  formatDateTime,
  formatLabel,
  formatSubscriptionStatus,
  parseApiDate,
} from "../src/utils/format.ts";

test("accepts ISO dates, Date objects, and epoch seconds or milliseconds", () => {
  const date = new Date("2026-01-15T03:04:05.500Z");
  const millis = date.getTime();
  for (const value of [date, date.toISOString(), millis, millis / 1000, String(millis), ` ${millis / 1000} `]) {
    assert.equal(parseApiDate(value).getTime(), millis);
  }
  assert.equal(parseApiDate(0).getTime(), 0);
  for (const value of [null, undefined, "", "   ", "invalid", Infinity, new Date(NaN)]) {
    assert.equal(formatDateTime(value), "");
  }
});

test("keeps each page's fallback labels and handles mixed numeric inputs", () => {
  assert.equal(formatLabel("tool__use-request"), "Tool Use Request");
  assert.equal(formatLabel(undefined), "None");
  assert.equal(formatLabel("", "General"), "General");
  assert.equal(formatSubscriptionStatus(undefined), "Unknown");
  assert.equal(formatCount("5000"), new Intl.NumberFormat().format(5000));
  assert.equal(formatCount("invalid"), "0");
});
