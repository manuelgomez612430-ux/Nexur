# Prompt para el panel web: sección "Nexi"

Copia todo lo que está debajo de la línea y pégalo en la IA que trabaja en el panel (SuperAdmin).

---

Agrega al panel de SuperAdmin de GoMezMart una sección nueva llamada **"Nexi"**, junto a la de Créditos IA. Usa el mismo estilo y la misma forma de llamar a Cloud Functions que ya usa el panel (Firebase `httpsCallable`, región `us-central1`, proyecto `naxor-9d571`).

## 1. Uso de Nexi (métricas)

Llama a la función `adminNexiUsageSummary` (solo SuperAdmin) con `{ days: 7 }` (de 1 a 60). Respuesta:

```json
{
  "days": 7,
  "since": "2026-12-10",
  "activeUsers": 12,
  "totals": { "aiQueries": 140, "localAnswers": 85, "actionsDone": 60, "actionsUndone": 3, "paidTasks": 0 },
  "byDay": { "2026-12-16": { "aiQueries": 20, "localAnswers": 9, "actionsDone": 7, "actionsUndone": 0, "paidTasks": 0 } },
  "topActions": [ { "type": "PRODUCTS_QUICK_SALE", "count": 25 } ]
}
```

Muestra:
- Tarjetas: usuarios activos, consultas con IA (cuestan dinero), respuestas gratis sin IA, acciones hechas, acciones deshechas, tareas pagadas con créditos.
- Un gráfico de barras por día con consultas con IA y respuestas gratis.
- Una tabla con las acciones más usadas (`topActions`). Traduce el tipo a texto: `PRODUCTS_QUICK_SALE` = Venta, `PRODUCTS_MULTI_SALE` = Ticket de varios productos, `PRODUCTS_CREDIT_SALE` = Venta al fiado, `PRODUCTS_CLOSE_CASH` = Cierre de caja, `PRODUCTS_CREATE_PRODUCT` = Producto nuevo, `PRODUCTS_UPDATE_PRODUCT` = Editar producto, `LOANS_CREATE_LOAN` = Préstamo, `HOTEL_CREATE_RESERVATION` = Reserva; para los demás muestra el tipo tal cual.
- Selector de 7, 30 o 60 días.

## 2. Tarifa de Nexi

Formulario que lee y guarda el documento `app_config/nexi_pricing` en Firestore:

| Campo | Qué es | Valor inicial |
|---|---|---|
| `enabled` | Si es `false`, Nexi no cobra créditos al pasar la cuota diaria del plan | `false` |
| `tasksPerCredit` | Cuántas tareas con IA paga 1 crédito (de 1 a 50) | `5` |
| `dailyPaidTasks` | Tope de tareas pagadas por usuario al día (de 1 a 500) | `150` |

Y estos campos del documento `app_config/global` (cuota diaria gratis por plan): `nexi_limit_free`, `nexi_limit_pro_15`, `nexi_limit_vip_30`.

Antes de guardar `enabled: true`, muestra una confirmación: "Desde ahora Nexi cobrará 1 crédito cada N tareas cuando el negocio pase su cuota diaria".
