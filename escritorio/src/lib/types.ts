// Modelos espejo de las entidades Room de la app Android (data/*.kt).
// En Firestore, los booleanos Kotlin "isX" se guardan como "x" (isDeleted -> deleted).

export interface Base {
  id: string;
  deleted?: boolean;
  isDeleted?: boolean;
}

export interface BusinessSettings extends Base {
  business_name?: string;
  business_type?: string;
  business_logo_url?: string;
  business_phone?: string;
  business_address?: string;
  business_description?: string;
  is_verified?: boolean;
  [k: string]: unknown;
}

// ---------- Tienda ----------
export interface Product extends Base {
  codigo?: string;
  nombre: string;
  categoria?: string;
  stock: number;
  precioCosto: number;
  precioVenta: number;
  timestamp?: number;
  expirationDate?: number;
  photoUrl?: string | null;
  publishToMarketplace?: boolean;
  location?: string;
  descripcion?: string;
}

export interface Sale extends Base {
  transactionId?: string;
  productId?: string;
  nombreProducto?: string;
  categoria?: string;
  cantidad: number;
  precioVenta?: number;
  costoUnitario?: number;
  total: number;
  paymentMethod?: string; // EFECTIVO, DIGITAL, TARJETA
  timestamp: number;
  documentType?: string; // BOLETA, FACTURA, NOTA_VENTA
  series?: string;
  correlative?: number;
  customerDoc?: string;
  customerName?: string;
  customerAddress?: string;
}

export type OrderStatus = "PENDING" | "ACCEPTED" | "EN_ROUTE" | "DELIVERED" | "CANCELLED" | "REJECTED";
export interface OrderItem {
  productId?: string;
  productName?: string;
  price?: number;
  quantity?: number;
  total?: number;
  photoUrl?: string;
}
export interface Order {
  id: string;
  buyerId: string;
  buyerName?: string;
  buyerPhone?: string;
  storeId: string;
  storeName?: string;
  items: OrderItem[];
  totalAmount: number;
  deliveryFee?: number;
  status: OrderStatus;
  timestamp?: unknown;
  deliveryAddress?: string;
  deliveryReference?: string;
  deliveryLat?: number;
  deliveryLng?: number;
  deliveryPersonId?: string;
}

export interface Customer extends Base {
  nombre: string;
  telefono?: string;
  direccion?: string | null;
  notas?: string | null;
  esVip?: boolean;
  fechaRegistro?: number;
}

export interface Expense extends Base {
  concepto: string;
  monto: number;
  categoria?: string;
  fecha: number;
  esFijo?: boolean;
  paid?: boolean;
  personal?: boolean;
  accountName?: string;
  colorHex?: string;
  businessSystem?: string;
}

export interface Debtor extends Base {
  nombre: string;
  telefono?: string;
  deudaTotal: number;
  fechaCobro?: number;
  ultimaActualizacion?: number;
}
export interface DebtDetail extends Base {
  debtorId: string;
  concepto: string;
  monto: number;
  fecha: number;
}

export interface Provider extends Base {
  nombre: string;
  contacto?: string;
  telefono?: string;
  categoria?: string;
  notas?: string | null;
}

export interface CashSession {
  id: string;
  startTime: number;
  endTime?: number | null;
  initialAmount: number;
  totalSales: number;
  totalExpenses: number;
  actualAmount?: number | null;
  note?: string | null;
  open?: boolean;
  deleted?: boolean;
}

export interface MovementLog extends Base {
  type: string;
  title: string;
  description?: string;
  value?: string;
  timestamp: number;
  colorHex?: string;
}

// ---------- Hotel ----------
export type RoomStatus = "FREE" | "OCCUPIED" | "DIRTY" | "MAINTENANCE" | "RESERVED";
export interface HotelRoom extends Base {
  number: string;
  floor: number;
  type: string; // SIMPLE, DOUBLE, MATRIMONIAL, SUITE
  status: RoomStatus;
  baseRate: number;
  description?: string | null;
  specificDescription?: string | null;
  photoUrl?: string | null;
  lastCleaned?: number;
}
export type BookingStatus = "CONFIRMED" | "CHECKED_IN" | "CHECKED_OUT" | "CANCELLED";
export interface HotelBooking extends Base {
  roomId: string;
  guestName: string;
  guestDoc?: string;
  guestPhone?: string;
  guestOrigin?: string | null;
  guestNationality?: string;
  checkInDate: number;
  checkOutDate: number;
  arrivalTime?: string | null;
  deposit?: number;
  initialNightsPaid?: number;
  totalAmount: number;
  status: BookingStatus;
  notes?: string | null;
  timestamp?: number;
}
export interface HotelClient extends Base {
  name: string;
  doc?: string;
  nationality?: string;
  phone?: string;
  origin?: string;
  notes?: string;
  clientTag?: string; // NORMAL, VIP, ALERT
  totalVisits?: number;
  lastVisitTimestamp?: number;
  createdAt?: number;
  updatedAt?: number;
}
export interface HotelCharge extends Base {
  bookingId: string;
  concept: string;
  amount: number;
  timestamp: number;
}
export interface HotelPayment extends Base {
  bookingId: string;
  amount: number;
  nightsPaid?: number;
  timestamp: number;
}
export interface HotelMaintenance extends Base {
  roomId: string;
  description: string;
  status: string; // PENDING, FIXED
  reportedBy?: string | null;
  timestamp: number;
}

// ---------- Préstamos ----------
export interface LoanClient extends Base {
  name: string;
  doc?: string;
  phone?: string;
  address?: string | null;
  score?: number;
}
export interface Loan extends Base {
  clientId: string;
  amount: number;
  interestRate: number;
  totalToPay: number;
  installmentsCount: number;
  frequency: string; // DAILY, WEEKLY, BIWEEKLY, MONTHLY, NONE
  startDate: number;
  createdAt: number;
  status: string; // ACTIVE, PAID, OVERDUE, REFINANCED
  lateFeeAmount?: number;
  graceDays?: number;
  collateralDescription?: string | null;
  personal?: boolean;
}
export interface LoanInstallment extends Base {
  loanId: string;
  installmentNumber: number;
  amount: number;
  amountPaid: number;
  lateFeePaid?: number;
  dueDate: number;
  status: string; // PENDING, PARTIAL, PAID
}
export interface LoanPayment extends Base {
  loanId: string;
  installmentId?: string | null;
  amount: number;
  lateFeeAmount?: number;
  type: number; // 0 = pago (entrada), 1 = aumento (salida)
  accountName?: string;
  timestamp: number;
}
