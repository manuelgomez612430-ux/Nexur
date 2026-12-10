/**
 * Catálogo único de permisos y roles del equipo (colaboradores).
 *
 * Fuente de verdad para:
 *  - las Cloud Functions de equipo (teamAccess.js), que solo guardan permisos de este catálogo;
 *  - la app, que lo pide con la función `teamGetCatalog` para pintar roles y permisos;
 *  - las reglas de Firestore (firestore.moderation.rules), que exigen estas mismas claves
 *    (test/teamCatalog.test.js comprueba que cada colección del catálogo esté en las reglas).
 *
 * Gestionar el equipo y editar la tienda virtual quedan solo para el dueño: no son permisos.
 */

const BUSINESS_TYPES = ["HOTEL", "PRODUCTS", "LOANS"];

/**
 * Permisos. `types` = negocios donde aplica (vacío = todos). `collections` = colecciones de
 * users/{dueño}/... que abre (documentación; las reglas son la que manda).
 * `appOnly` = no protege datos en el servidor, solo muestra u oculta una pantalla.
 */
const PERMISSIONS = {
  // ----- Comunes -----
  cash: {
    label: "Caja: abrir, cerrar y ver arqueos",
    types: [],
    collections: ["cash_sessions"],
  },
  expenses: {
    label: "Gastos, proveedores y cuentas por pagar",
    types: [],
    collections: ["expenses", "expense_categories", "expense_settings", "providers", "business_debts", "commitments", "accounts"],
  },
  credit: {
    label: "Fiados y cuentas por cobrar",
    types: ["PRODUCTS", "HOTEL"],
    collections: ["debtors", "debt_details"],
  },
  history: {
    label: "Ver el historial de movimientos",
    types: [],
    collections: ["movement_logs"],
  },
  metrics: {
    label: "Ver métricas y metas",
    types: [],
    collections: [],
    appOnly: true,
  },
  "team.tasks": {
    label: "Coordinar tareas: crear, delegar y programar",
    types: [],
    collections: ["team_tasks"],
  },
  "team.activity": {
    label: "Ver la actividad del negocio",
    types: [],
    collections: ["team_activity"],
  },
  "team.payroll": {
    label: "Pagos al personal: programar y registrar",
    types: [],
    collections: ["team_payroll", "team_payments"],
  },
  // Chat del negocio (functions/businessChat.js): business_inbox/{dueño}/threads/... fuera de users/.
  "chat.business": {
    label: "Atender el chat del negocio (clientes, pedidos y delivery)",
    types: [],
    collections: ["business_inbox"],
  },

  // ----- Hotel -----
  "hotel.frontdesk": {
    label: "Recepción: check-in, check-out y cobros",
    types: ["HOTEL"],
    collections: ["hotel_bookings", "hotel_charges", "hotel_payments", "hotel_clients"],
  },
  "hotel.bookings": {
    label: "Reservas y solicitudes de reserva",
    types: ["HOTEL"],
    collections: ["hotel_bookings", "booking_requests"],
  },
  "hotel.guests": {
    label: "Ver el registro de huéspedes (con DNI)",
    types: ["HOTEL"],
    collections: ["hotel_clients"],
  },
  "hotel.housekeeping": {
    label: "Limpieza: cambiar el estado de las habitaciones",
    types: ["HOTEL"],
    collections: [],
  },
  "hotel.maintenance": {
    label: "Reportar y gestionar averías",
    types: ["HOTEL"],
    collections: ["hotel_maintenance"],
  },
  "hotel.tools": {
    label: "Herramientas e insumos del hotel",
    types: ["HOTEL"],
    collections: ["hotel_tools"],
  },
  "hotel.rooms.edit": {
    label: "Crear y editar habitaciones y precios",
    types: ["HOTEL"],
    collections: ["hotel_rooms"],
  },
  "hotel.map": {
    label: "Editar el plano del hotel",
    types: ["HOTEL"],
    collections: ["hotel_layouts", "hotel_room_layouts"],
  },

  // ----- Productos -----
  "products.sell": {
    label: "Vender, cobrar y atender pedidos",
    types: ["PRODUCTS"],
    collections: ["sales", "customers"],
  },
  "products.catalog": {
    label: "Crear y editar productos, precios y stock",
    types: ["PRODUCTS"],
    collections: ["inventory", "products"],
  },

  // ----- Préstamos -----
  "loans.collect": {
    label: "Cobrar cuotas",
    types: ["LOANS"],
    collections: ["loan_installments", "loan_payments"],
  },
  "loans.manage": {
    label: "Crear préstamos y clientes",
    types: ["LOANS"],
    collections: ["loan_clients", "loans"],
  },
  "loans.expenses": {
    label: "Gastos y presupuesto de préstamos",
    types: ["LOANS"],
    collections: ["loan_expenses", "loan_expenses_system", "loan_budgets"],
  },
};

const FINANCE = ["cash", "expenses", "history", "metrics"];
/** Administración coordina tareas y ve la actividad; Finanzas además maneja los pagos al personal. */
const COORDINATION = ["team.tasks", "team.activity"];
const FINANCE_TEAM = ["team.activity", "team.payroll"];

/** Roles = plantillas de permisos por negocio. El dueño puede ajustar los permisos de cada persona. */
const ROLES = {
  HOTEL: {
    frontdesk: { label: "Recepción", permissions: ["hotel.frontdesk", "hotel.bookings", "hotel.guests", "hotel.housekeeping", "hotel.maintenance", "chat.business"] },
    housekeeping: { label: "Limpieza", permissions: ["hotel.housekeeping", "hotel.maintenance"] },
    maintenance: { label: "Mantenimiento", permissions: ["hotel.maintenance", "hotel.tools", "hotel.housekeeping"] },
    admin: {
      label: "Administración",
      permissions: ["hotel.frontdesk", "hotel.bookings", "hotel.guests", "hotel.housekeeping", "hotel.maintenance", "hotel.tools", "hotel.rooms.edit", "hotel.map", "credit", "chat.business", ...FINANCE, ...COORDINATION],
    },
    finance: { label: "Finanzas", permissions: [...FINANCE, ...FINANCE_TEAM] },
  },
  PRODUCTS: {
    seller: { label: "Ventas", permissions: ["products.sell", "credit", "chat.business"] },
    stock: { label: "Almacén", permissions: ["products.catalog"] },
    admin: { label: "Administración", permissions: ["products.sell", "products.catalog", "credit", "chat.business", ...FINANCE, ...COORDINATION] },
    finance: { label: "Finanzas", permissions: [...FINANCE, ...FINANCE_TEAM] },
  },
  LOANS: {
    collector: { label: "Cobranza", permissions: ["loans.collect"] },
    advisor: { label: "Asesor", permissions: ["loans.collect", "loans.manage", "chat.business"] },
    admin: { label: "Administración", permissions: ["loans.collect", "loans.manage", "loans.expenses", "chat.business", ...FINANCE, ...COORDINATION] },
    finance: { label: "Finanzas", permissions: [...FINANCE, ...FINANCE_TEAM] },
  },
};

const DEFAULT_ROLE = { HOTEL: "frontdesk", PRODUCTS: "seller", LOANS: "collector" };

function normalizeBusinessType(raw) {
  const t = String(raw || "").trim().toUpperCase();
  return BUSINESS_TYPES.includes(t) ? t : "";
}

/** ¿El permiso existe y aplica a alguno de esos negocios? */
function permissionAppliesTo(key, businessTypes) {
  const p = PERMISSIONS[key];
  if (!p) return false;
  if (p.types.length === 0) return true;
  return businessTypes.some((t) => p.types.includes(t));
}

/** Plantilla del rol, o null si el rol no existe para ese negocio. */
function roleTemplate(businessType, role) {
  const r = ROLES[businessType]?.[String(role || "").trim()];
  return r ? { ...r, permissions: [...r.permissions] } : null;
}

/**
 * Limpia un mapa de permisos que viene del cliente: solo claves del catálogo que apliquen a
 * esos negocios y solo valores `true` (lo que no está, no se tiene). Pura.
 */
function sanitizePermissions(raw, businessTypes) {
  const out = {};
  if (!raw || typeof raw !== "object" || Array.isArray(raw)) return out;
  for (const [key, value] of Object.entries(raw)) {
    if (value === true && permissionAppliesTo(key, businessTypes)) out[key] = true;
  }
  return out;
}

/** Permisos del rol como mapa {clave: true}. */
function permissionsForRole(businessType, role) {
  const tpl = roleTemplate(businessType, role);
  if (!tpl) return null;
  return Object.fromEntries(tpl.permissions.map((k) => [k, true]));
}

/** Catálogo para la app (sin funciones ni datos internos). */
function publicCatalog() {
  return {
    version: 1,
    businessTypes: [...BUSINESS_TYPES],
    permissions: Object.entries(PERMISSIONS).map(([key, p]) => ({
      key,
      label: p.label,
      types: [...p.types],
      appOnly: p.appOnly === true,
    })),
    roles: Object.fromEntries(
      Object.entries(ROLES).map(([type, roles]) => [
        type,
        Object.entries(roles).map(([key, r]) => ({ key, label: r.label, permissions: [...r.permissions] })),
      ])
    ),
    defaultRole: { ...DEFAULT_ROLE },
  };
}

module.exports = {
  BUSINESS_TYPES,
  PERMISSIONS,
  ROLES,
  DEFAULT_ROLE,
  normalizeBusinessType,
  permissionAppliesTo,
  roleTemplate,
  sanitizePermissions,
  permissionsForRole,
  publicCatalog,
};
