const numberFormat = new Intl.NumberFormat();
const dateTimeFormat = new Intl.DateTimeFormat(undefined, {
  dateStyle: "medium",
  timeStyle: "short",
});
const epochSecondsCutoff = 10_000_000_000;

type ApiDateValue = Date | number | string | null | undefined;

export function parseApiDate(value: ApiDateValue): Date | null {
  if (value == null) return null;
  if (typeof value === "string") {
    value = value.trim();
    if (!value) return null;
    if (/^-?\d+(\.\d+)?$/.test(value)) value = Number(value);
  }
  if (typeof value === "number" && Math.abs(value) < epochSecondsCutoff) {
    value *= 1000;
  }
  const date = value instanceof Date ? value : new Date(value);
  return Number.isFinite(date.getTime()) ? date : null;
}

export function formatDateTime(value: ApiDateValue, format = dateTimeFormat): string {
  const date = parseApiDate(value);
  return date ? format.format(date) : "";
}

export function formatCount(value: number | string | undefined): string {
  const count = Number(value || 0);
  return Number.isFinite(count) ? numberFormat.format(count) : "0";
}

export function formatLabel(value: string | undefined, fallback = "None"): string {
  if (!value) return fallback;
  return value
    .split(/[_-]+/)
    .filter(Boolean)
    .map((part) => part[0].toUpperCase() + part.slice(1))
    .join(" ");
}

export function formatSubscriptionStatus(value: string | undefined): string {
  return formatLabel(value, "Unknown");
}
