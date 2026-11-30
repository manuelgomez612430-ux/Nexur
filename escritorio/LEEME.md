# GoMezMart Negocios — programa de escritorio (Windows)

Panel para que los negocios de Nexur/GoMezMart gestionen su tienda desde la PC.
Usa **el mismo proyecto Firebase (`naxor-9d571`)** y las mismas colecciones que la app Android,
así que todo lo que se hace aquí aparece al instante en el celular y viceversa.

**Tecnología:** Electron + React + TypeScript + Vite + Firebase Web SDK.

## Qué incluye (v2.0)

**Interfaz:** menú lateral por módulos (se puede contraer con Ctrl+B), buscador global (Ctrl+K) de páginas, productos, clientes y huéspedes, modo claro/oscuro, indicador de conexión, avisos y confirmaciones propias, tablas con orden, búsqueda, paginación y exportación a Excel.

**Tienda:** Resumen (ventas, utilidad, medios de pago, más vendidos, stock bajo, actividad) · Caja / punto de venta (lector de código de barras, boleta/factura/nota de venta, vuelto, ítem libre, impresión de ticket, F2/F9, historial de cierres) · Pedidos del Mercado (alertas con sonido, aceptar, rechazar, en camino, entregado, mapa y WhatsApp) · Productos (stock, márgenes, precio sugerido, ingresos/salidas de mercadería, vencimientos) · Ventas (por ticket, anulación con devolución de stock, ventas por hora) · Gastos (categorías, presupuestos, personales) · Deudores/fiado (abonos, historial, recordatorio por WhatsApp) · Clientes · Proveedores · Movimientos.

**Hotel:** mapa de habitaciones por piso con estados (libre, ocupada, por limpiar, mantenimiento, reservada) · check-in y reservas · ficha de estadía con cargos, pagos, saldo, cambio de salida y check-out · huéspedes con etiquetas VIP/alerta · mantenimiento.

**Préstamos:** panel de cartera y mora · cobranza del día/atrasados/7 días · préstamos con cronograma, mora y días de gracia · registro de pagos repartidos entre cuotas (igual que la app) · clientes con puntualidad.

Todo se guarda en las mismas colecciones de Firestore que la app, con el campo `syncUpdatedAt` que exige la `SyncCompatibilityPolicy` del celular.

## Forma rápida: doble clic

1. Haz **doble clic en `CREAR-INSTALADOR.bat`** (la configuración de Firebase ya viene incluida en `src/lib/firebaseConfig.ts`).
2. Al terminar se abre la carpeta `release` con **GoMezMart Negocios Setup 1.0.0.exe**. Ese es el instalador que puedes compartir con los negocios.

## Configuración (solo una vez)

1. **Registra una App Web en Firebase**
   Consola de Firebase → proyecto `naxor-9d571` → ⚙ Configuración del proyecto → *Tus apps* → **Agregar app → Web (</>)**.
   Copia los valores `apiKey`, `messagingSenderId` y `appId`.
2. Copia `.env.example` como `.env` y pega esos valores.
3. **Inicio de sesión con Google:** en Firebase → Authentication → Settings → *Dominios autorizados*,
   verifica que `localhost` esté en la lista (viene por defecto).
4. Instala Node.js 20 o superior y, en esta carpeta, ejecuta:

```bash
npm install
```

## Uso

```bash
npm run dev     # abre el programa en modo desarrollo (recarga en vivo)
npm run dist    # genera el instalador .exe en la carpeta release/
```

El instalador crea el acceso directo **GoMezMart Negocios** en el escritorio.

## Notas importantes

- **Mismas reglas de seguridad:** el programa usa tus `firestore.moderation.rules`; no hay acceso extra.
- **Productos editados desde la PC:** se guardan con `timestamp` nuevo y `merge`, así la
  `SyncCompatibilityPolicy` del celular acepta el cambio remoto. El campo `marketplaceEligible`
  lo calcula la app (`ProductMarketplacePolicy`); si un producto nuevo no aparece en el Mercado,
  ábrelo y guárdalo una vez desde el celular.
- **Fotos:** se siguen subiendo desde la app (Supabase Storage). El programa solo las muestra.
- **Colaboradores:** por ahora el programa abre el negocio de la cuenta que inicia sesión (dueño).

## Siguientes pasos sugeridos

Registrar ventas (caja/POS) desde la PC, módulos de Hotel y Préstamos, chat con compradores,
modo colaborador y subida de fotos a Supabase.
