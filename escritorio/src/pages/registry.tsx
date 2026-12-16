import type { ComponentType } from "react";
import type { Module } from "../lib/app";
import Resumen from "./tienda/Resumen";
import Caja from "./tienda/Caja";
import Pedidos from "./tienda/Pedidos";
import Productos from "./tienda/Productos";
import Ventas from "./tienda/Ventas";
import Gastos from "./tienda/Gastos";
import Deudores from "./tienda/Deudores";
import Proveedores from "./tienda/Proveedores";
import Clientes from "./tienda/Clientes";
import Movimientos from "./tienda/Movimientos";
import HotelPanel from "./hotel/HotelPanel";
import Reservas from "./hotel/Reservas";
import Huespedes from "./hotel/Huespedes";
import Mantenimiento from "./hotel/Mantenimiento";
import PrestamosPanel from "./prestamos/PrestamosPanel";
import Prestamos from "./prestamos/Prestamos";
import ClientesPrestamo from "./prestamos/ClientesPrestamo";
import Cobranza from "./prestamos/Cobranza";
import Ajustes from "./Ajustes";

export interface PageDef {
  id: string;
  label: string;
  icon: string;
  module: Module | "GENERAL";
  component: ComponentType<{ go: (id: string) => void }>;
  hint?: string;
}

export const PAGES: PageDef[] = [
  { id: "resumen", label: "Resumen", icon: "◈", module: "PRODUCTS", component: Resumen, hint: "Indicadores del día y del mes" },
  { id: "caja", label: "Caja (vender)", icon: "🧾", module: "PRODUCTS", component: Caja, hint: "Registrar ventas, notas de venta y cierres de caja" },
  { id: "pedidos", label: "Pedidos", icon: "🛵", module: "PRODUCTS", component: Pedidos, hint: "Pedidos del Mercado GoMezMart" },
  { id: "productos", label: "Productos", icon: "📦", module: "PRODUCTS", component: Productos, hint: "Inventario, precios y stock" },
  { id: "ventas", label: "Ventas", icon: "📈", module: "PRODUCTS", component: Ventas, hint: "Historial, comprobantes y anulaciones" },
  { id: "gastos", label: "Gastos", icon: "💸", module: "PRODUCTS", component: Gastos, hint: "Gastos del negocio por categoría" },
  { id: "deudores", label: "Deudores (fiado)", icon: "📒", module: "PRODUCTS", component: Deudores, hint: "Cuentas por cobrar y abonos" },
  { id: "clientes", label: "Clientes", icon: "👥", module: "PRODUCTS", component: Clientes },
  { id: "proveedores", label: "Proveedores", icon: "🚚", module: "PRODUCTS", component: Proveedores },
  { id: "movimientos", label: "Movimientos", icon: "🕘", module: "PRODUCTS", component: Movimientos, hint: "Historial de actividad del negocio" },

  { id: "hotel", label: "Panel del hotel", icon: "🏨", module: "HOTEL", component: HotelPanel, hint: "Habitaciones y ocupación" },
  { id: "reservas", label: "Reservas", icon: "🛎", module: "HOTEL", component: Reservas, hint: "Check-in, check-out, cargos y pagos" },
  { id: "huespedes", label: "Huéspedes", icon: "🧳", module: "HOTEL", component: Huespedes },
  { id: "mantenimiento", label: "Mantenimiento", icon: "🛠", module: "HOTEL", component: Mantenimiento },

  { id: "prestamos-panel", label: "Panel de préstamos", icon: "🏦", module: "LOANS", component: PrestamosPanel, hint: "Cartera, cobros y morosidad" },
  { id: "cobranza", label: "Cobranza del día", icon: "📅", module: "LOANS", component: Cobranza, hint: "Cuotas que vencen hoy y atrasadas" },
  { id: "prestamos", label: "Préstamos", icon: "💰", module: "LOANS", component: Prestamos },
  { id: "clientes-prestamo", label: "Clientes", icon: "🪪", module: "LOANS", component: ClientesPrestamo },

  { id: "ajustes", label: "Ajustes del negocio", icon: "⚙", module: "GENERAL", component: Ajustes },
];

export const MODULE_LABEL: Record<string, string> = { PRODUCTS: "Tienda", HOTEL: "Hotel", LOANS: "Préstamos", GENERAL: "General" };
