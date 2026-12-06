const money = new Intl.NumberFormat("es-PE", { style: "currency", currency: "PEN", minimumFractionDigits: 2 });
export const soles = (n: number | undefined | null) => money.format(Number(n) || 0);
export const num = (n: unknown) => Number(n) || 0;

export function toMillis(v: unknown): number {
  if (v == null) return 0;
  if (typeof v === "number") return v;
  if (typeof v === "string") return Number(v) || Date.parse(v) || 0;
  if (v instanceof Date) return v.getTime();
  if (typeof v === "object" && v && "toMillis" in v && typeof (v as { toMillis: unknown }).toMillis === "function")
    return (v as { toMillis: () => number }).toMillis();
  if (typeof v === "object" && v && "seconds" in v) return Number((v as { seconds: number }).seconds) * 1000;
  return 0;
}

const dt = new Intl.DateTimeFormat("es-PE", { day: "2-digit", month: "short", hour: "2-digit", minute: "2-digit" });
const d = new Intl.DateTimeFormat("es-PE", { day: "2-digit", month: "short", year: "numeric" });
const dShort = new Intl.DateTimeFormat("es-PE", { day: "2-digit", month: "short" });
export const fecha = (v: unknown) => { const ms = toMillis(v); return ms ? dt.format(new Date(ms)) : "—"; };
export const dia = (v: unknown) => { const ms = toMillis(v); return ms ? d.format(new Date(ms)) : "—"; };
export const diaCorto = (v: unknown) => { const ms = toMillis(v); return ms ? dShort.format(new Date(ms)) : "—"; };

export const DAY = 86_400_000;
export const startOfDay = (x = new Date()) => new Date(x.getFullYear(), x.getMonth(), x.getDate()).getTime();
export const startOfMonth = (x = new Date()) => new Date(x.getFullYear(), x.getMonth(), 1).getTime();
export const daysBetween = (a: number, b: number) => Math.max(1, Math.round((startOfDay(new Date(b)) - startOfDay(new Date(a))) / DAY));

export const isRemoved = (x: { isDeleted?: boolean; deleted?: boolean } | null | undefined) => Boolean(x && (x.isDeleted || x.deleted));
export const alive = <T extends { isDeleted?: boolean; deleted?: boolean }>(arr: T[]) => arr.filter((x) => !isRemoved(x));

/** yyyy-mm-dd para <input type=date> */
export const toInputDate = (ms: number) => {
  if (!ms) return "";
  const x = new Date(ms);
  return `${x.getFullYear()}-${String(x.getMonth() + 1).padStart(2, "0")}-${String(x.getDate()).padStart(2, "0")}`;
};
export const fromInputDate = (s: string) => {
  if (!s) return 0;
  const [y, m, dd] = s.split("-").map(Number);
  return new Date(y, m - 1, dd, 12).getTime();
};

export function phoneLink(phone?: string) {
  let p = (phone || "").replace(/\D/g, "");
  if (!p) return "";
  if (p.length === 9) p = "51" + p;
  return `https://wa.me/${p}`;
}

const CSV_FORMULA_PREFIX = /^[=+@\t\r]/;
const CSV_PURE_NEGATIVE_NUMBER = /^-\d+(\.\d+)?$/;

function sanitizeCsvCell(value: string | number | null | undefined): string {
  if (typeof value === "number") return Number.isFinite(value) ? String(value) : "";
  const raw = String(value ?? "");
  const trimmedStart = raw.replace(/^ +/, "");
  const isDangerous =
    CSV_FORMULA_PREFIX.test(raw) ||
    CSV_FORMULA_PREFIX.test(trimmedStart) ||
    ((raw.startsWith("-") || trimmedStart.startsWith("-")) && !CSV_PURE_NEGATIVE_NUMBER.test(trimmedStart));
  return isDangerous ? `'${raw}` : raw;
}

export function downloadCsv(filename: string, rows: (string | number)[][]) {
  const csv =
    "\uFEFF" +
    rows.map((r) => r.map((c) => `"${sanitizeCsvCell(c).replace(/"/g, '""')}"`).join(";")).join("\r\n");
  const a = document.createElement("a");
  a.href = URL.createObjectURL(new Blob([csv], { type: "text/csv;charset=utf-8" }));
  a.download = filename;
  a.click();
  setTimeout(() => URL.revokeObjectURL(a.href), 1000);
}

export const pct = (a: number, b: number) => (b ? Math.round((a / b) * 100) : 0);
