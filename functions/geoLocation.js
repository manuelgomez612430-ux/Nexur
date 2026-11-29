/**
 * Resolución Global de Ubicación General (`APPROXIMATE`) por IP / Headers de Google Cloud.
 *
 * Permite identificar automáticamente el país, región y ciudad del usuario en cualquier
 * parte del mundo (Perú, China, Taiwán, México, EE.UU., Europa, etc.) sin requerir
 * permiso de GPS ni formularios manuales.
 *
 * Estrategia en cascada (rápida, privada y resiliente):
 * 1. Caché en memoria por IP (TTL 30 min, máx 2000 entradas) -> < 15 ms.
 * 2. Headers nativos de Google Cloud (`x-appengine-country`, `x-appengine-region`, `x-appengine-city`).
 * 3. Proveedor GeoIP HTTPS sin API key (`https://ipwho.is/<ip>`, timeout 2.5s).
 * 4. Proveedor de respaldo (`http://ip-api.com/json/<ip>`, timeout 2.5s).
 */

const marketplaceIndex = require("./marketplaceIndex");

const IP_CACHE = new Map();
const IP_CACHE_TTL_MS = 30 * 60 * 1000;
const IP_CACHE_MAX_SIZE = 2000;

const COORD_CACHE = new Map();
const COORD_CACHE_TTL_MS = 24 * 60 * 60 * 1000;
const COORD_CACHE_MAX_SIZE = 3000;

const ADMIN_PREFIX_REGEX =
  /^(?:provincia\s+de\s+|distrito\s+de\s+|departamento\s+de\s+|municipalidad\s+(?:provincial|distrital)\s+de\s+|municipalidad\s+de\s+|ciudad\s+de\s+|regi[oó]n\s+(?:de\s+)?|province\s+of\s+|district\s+of\s+)/i;

function cleanPlaceLabel(raw) {
  let clean = marketplaceIndex.cleanCityLabel(raw || "");
  if (!clean) return "";
  clean = clean.replace(ADMIN_PREFIX_REGEX, "").trim();
  return clean;
}

let regionDisplayNamesEs = null;
try {
  regionDisplayNamesEs = new Intl.DisplayNames(["es"], { type: "region" });
} catch (_) {
  regionDisplayNamesEs = null;
}

function resolveCountryNameSpanish(countryCode, fallbackName = "") {
  const code = String(countryCode || "").trim().toUpperCase();
  if (/^[A-Z]{2}$/.test(code)) {
    if (regionDisplayNamesEs) {
      try {
        const display = regionDisplayNamesEs.of(code);
        if (display && display.toUpperCase() !== code) {
          return display;
        }
      } catch (_) {}
    }
    return marketplaceIndex.resolveCountryName(code, fallbackName);
  }
  return String(fallbackName || "").trim();
}

function isPrivateOrLoopbackIp(ip) {
  if (!ip) return true;
  const clean = ip.trim().toLowerCase();
  if (
    clean === "::1" ||
    clean === "127.0.0.1" ||
    clean === "localhost" ||
    clean.startsWith("10.") ||
    clean.startsWith("192.168.") ||
    clean.startsWith("fc") ||
    clean.startsWith("fd") ||
    clean.startsWith("fe80:")
  ) {
    return true;
  }
  const m172 = /^172\.(\d+)\./.exec(clean);
  if (m172) {
    const second = Number(m172[1]);
    if (second >= 16 && second <= 31) return true;
  }
  return false;
}

function extractClientIp(req) {
  const xff = req.headers["x-forwarded-for"];
  if (typeof xff === "string" && xff.trim().length > 0) {
    const candidates = xff.split(",").map((s) => s.trim()).filter(Boolean);
    for (const candidate of candidates) {
      if (!isPrivateOrLoopbackIp(candidate)) {
        return candidate;
      }
    }
  }
  const direct = String(req.ip || req.socket?.remoteAddress || "").replace(/^::ffff:/, "").trim();
  if (direct && !isPrivateOrLoopbackIp(direct)) {
    return direct;
  }
  return "";
}

function getFromCache(ip) {
  if (!ip) return null;
  const entry = IP_CACHE.get(ip);
  if (!entry) return null;
  if (Date.now() > entry.expiresAt) {
    IP_CACHE.delete(ip);
    return null;
  }
  return entry.value;
}

function saveToCache(ip, value) {
  if (!ip || !value || !value.countryCode) return;
  if (IP_CACHE.size >= IP_CACHE_MAX_SIZE) {
    const oldestKey = IP_CACHE.keys().next().value;
    if (oldestKey) IP_CACHE.delete(oldestKey);
  }
  IP_CACHE.set(ip, { value, expiresAt: Date.now() + IP_CACHE_TTL_MS });
}

function parseAppEngineHeaders(req) {
  const rawCountry = String(req.headers["x-appengine-country"] || "").trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(rawCountry) || rawCountry === "ZZ") {
    return null;
  }
  const rawCity = String(req.headers["x-appengine-city"] || "").trim();
  const rawRegion = String(req.headers["x-appengine-region"] || "").trim();
  const rawLatLng = String(req.headers["x-appengine-citylatlong"] || "").trim();

  let lat = 0;
  let lng = 0;
  if (rawLatLng.includes(",")) {
    const parts = rawLatLng.split(",");
    const pLat = Number(parts[0]);
    const pLng = Number(parts[1]);
    if (Number.isFinite(pLat) && Number.isFinite(pLng)) {
      lat = pLat;
      lng = pLng;
    }
  }

  // Decodificar ciudad si viene URL-encoded o en minúsculas
  let city = "";
  if (rawCity && rawCity !== "?") {
    try {
      city = decodeURIComponent(rawCity);
    } catch (_) {
      city = rawCity;
    }
    city = marketplaceIndex.cleanCityLabel(city);
    if (city && city === city.toLowerCase()) {
      city = city.replace(/\b\w/g, (c) => c.toUpperCase());
    }
  }

  return {
    city,
    region: rawRegion && rawRegion !== "?" ? rawRegion : "",
    countryCode: rawCountry,
    country: resolveCountryNameSpanish(rawCountry),
    lat,
    lng,
    source: "CLOUD_GEO_HEADER",
  };
}

async function fetchJsonWithTimeout(url, timeoutMs = 2500) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), timeoutMs);
  try {
    const res = await fetch(url, {
      method: "GET",
      headers: { Accept: "application/json", "User-Agent": "GoMezMart-GeoEngine/1.0" },
      signal: controller.signal,
    });
    if (!res.ok) return null;
    return await res.json();
  } catch (_) {
    return null;
  } finally {
    clearTimeout(timer);
  }
}

async function lookupIpWhoIs(ip) {
  const url = ip ? `https://ipwho.is/${encodeURIComponent(ip)}` : "https://ipwho.is/";
  const json = await fetchJsonWithTimeout(url, 2500);
  if (!json || json.success !== true) return null;

  const countryCode = String(json.country_code || "").trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(countryCode)) return null;

  return {
    city: marketplaceIndex.cleanCityLabel(json.city || ""),
    region: String(json.region || "").trim(),
    countryCode,
    country: resolveCountryNameSpanish(countryCode, json.country || ""),
    lat: Number.isFinite(Number(json.latitude)) ? Number(json.latitude) : 0,
    lng: Number.isFinite(Number(json.longitude)) ? Number(json.longitude) : 0,
    source: "NETWORK_IP",
  };
}

async function lookupIpApiCom(ip) {
  if (!ip) return null;
  const url = `http://ip-api.com/json/${encodeURIComponent(ip)}?fields=status,country,countryCode,regionName,city,lat,lon&lang=es`;
  const json = await fetchJsonWithTimeout(url, 2500);
  if (!json || json.status !== "success") return null;

  const countryCode = String(json.countryCode || "").trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(countryCode)) return null;

  return {
    city: marketplaceIndex.cleanCityLabel(json.city || ""),
    region: String(json.regionName || "").trim(),
    countryCode,
    country: resolveCountryNameSpanish(countryCode, json.country || ""),
    lat: Number.isFinite(Number(json.lat)) ? Number(json.lat) : 0,
    lng: Number.isFinite(Number(json.lon)) ? Number(json.lon) : 0,
    source: "NETWORK_IP",
  };
}

async function lookupReverseBigDataCloud(lat, lng) {
  const url =
    `https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=${encodeURIComponent(lat)}` +
    `&longitude=${encodeURIComponent(lng)}&localityLanguage=es`;
  const json = await fetchJsonWithTimeout(url, 3000);
  if (!json || typeof json !== "object") return null;

  const countryCode = String(json.countryCode || "").trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(countryCode)) return null;

  const rawCity =
    cleanPlaceLabel(json.city) ||
    cleanPlaceLabel(json.locality) ||
    cleanPlaceLabel(
      Array.isArray(json.localityInfo?.administrative)
        ? json.localityInfo.administrative
            .slice()
            .sort((a, b) => (b.adminLevel || 0) - (a.adminLevel || 0))
            .map((a) => cleanPlaceLabel(a?.name))
            .find((n) => n && n.toLowerCase() !== String(json.countryName || "").toLowerCase()) || ""
        : ""
    );

  const region = cleanPlaceLabel(json.principalSubdivision || "");
  const postalCode = String(json.postcode || "").trim();

  return {
    city: rawCity,
    region,
    countryCode,
    country: resolveCountryNameSpanish(countryCode, json.countryName || ""),
    postalCode,
    lat,
    lng,
    source: "GPS_REVERSE_CLOUD",
  };
}

async function lookupReverseNominatim(lat, lng) {
  const url =
    `https://nominatim.openstreetmap.org/reverse?format=jsonv2&lat=${encodeURIComponent(lat)}` +
    `&lon=${encodeURIComponent(lng)}&accept-language=es&zoom=12`;
  const json = await fetchJsonWithTimeout(url, 3200);
  if (!json || !json.address || typeof json.address !== "object") return null;

  const addr = json.address;
  const countryCode = String(addr.country_code || "").trim().toUpperCase();
  if (!/^[A-Z]{2}$/.test(countryCode)) return null;

  const rawCity =
    cleanPlaceLabel(addr.city) ||
    cleanPlaceLabel(addr.town) ||
    cleanPlaceLabel(addr.village) ||
    cleanPlaceLabel(addr.municipality) ||
    cleanPlaceLabel(addr.county) ||
    cleanPlaceLabel(addr.state_district);

  const region = cleanPlaceLabel(addr.state || addr.region || "");
  const postalCode = String(addr.postcode || "").trim();

  return {
    city: rawCity,
    region,
    countryCode,
    country: resolveCountryNameSpanish(countryCode, addr.country || ""),
    postalCode,
    lat,
    lng,
    source: "GPS_REVERSE_CLOUD",
  };
}

async function resolveCoordinatesReverseGeocode(lat, lng) {
  const cellKey = `${lat.toFixed(2)},${lng.toFixed(2)}`;
  const cached = COORD_CACHE.get(cellKey);
  if (cached && Date.now() <= cached.expiresAt) {
    return { ok: true, ...cached.value, lat, lng, accuracyMode: "PRECISE", cached: true };
  }

  let resolved = await lookupReverseBigDataCloud(lat, lng);
  if (!resolved || !resolved.city) {
    const nominatim = await lookupReverseNominatim(lat, lng);
    if (nominatim) {
      resolved = resolved
        ? {
            ...resolved,
            city: resolved.city || nominatim.city,
            region: resolved.region || nominatim.region,
            postalCode: resolved.postalCode || nominatim.postalCode,
          }
        : nominatim;
    }
  }

  if (resolved && resolved.countryCode) {
    if (COORD_CACHE.size >= COORD_CACHE_MAX_SIZE) {
      const oldestKey = COORD_CACHE.keys().next().value;
      if (oldestKey) COORD_CACHE.delete(oldestKey);
    }
    COORD_CACHE.set(cellKey, { value: resolved, expiresAt: Date.now() + COORD_CACHE_TTL_MS });
    return { ok: true, ...resolved, lat, lng, accuracyMode: "PRECISE", cached: false };
  }

  return null;
}

async function resolveApproximateLocationForRequest(req) {
  // 0. Si el cliente envía coordenadas GPS reales (`?lat=...&lng=...`), hacer Reverse Geocoding exacto
  //    y NUNCA reemplazarlo por GeoIP de la red.
  const qLat = Number(req.query?.lat);
  const qLng = Number(req.query?.lng);
  if (
    req.query?.lat !== undefined &&
    req.query?.lng !== undefined &&
    Number.isFinite(qLat) &&
    Number.isFinite(qLng) &&
    Math.abs(qLat) <= 90 &&
    Math.abs(qLng) <= 180 &&
    (Math.abs(qLat) > 0.0001 || Math.abs(qLng) > 0.0001)
  ) {
    const fromCoords = await resolveCoordinatesReverseGeocode(qLat, qLng);
    if (fromCoords) {
      return fromCoords;
    }
  }

  const clientIp = extractClientIp(req);

  // 1. Caché en memoria por IP
  const cached = getFromCache(clientIp);
  if (cached) {
    return { ok: true, ...cached, accuracyMode: "APPROXIMATE", cached: true };
  }

  // 2. Headers GeoIP nativos de Google Cloud (si incluyen ciudad y país)
  const fromHeaders = parseAppEngineHeaders(req);
  if (fromHeaders && fromHeaders.countryCode && fromHeaders.city) {
    saveToCache(clientIp, fromHeaders);
    return { ok: true, ...fromHeaders, accuracyMode: "APPROXIMATE", cached: false };
  }

  // 3. Proveedor GeoIP mundial por IP (ipwho.is -> fallback ip-api.com)
  let resolved = null;
  if (clientIp) {
    resolved = await lookupIpWhoIs(clientIp);
    if (!resolved) {
      resolved = await lookupIpApiCom(clientIp);
    }
  }

  // 4. Si los headers al menos traían país, combinarlos como respaldo seguro
  if (!resolved && fromHeaders) {
    resolved = fromHeaders;
  }

  if (resolved) {
    saveToCache(clientIp, resolved);
    return { ok: true, ...resolved, accuracyMode: "APPROXIMATE", cached: false };
  }

  return {
    ok: false,
    city: "",
    region: "",
    country: "",
    countryCode: "",
    lat: 0,
    lng: 0,
    source: "UNAVAILABLE",
    accuracyMode: "APPROXIMATE",
    cached: false,
  };
}

module.exports = {
  resolveCountryNameSpanish,
  extractClientIp,
  resolveCoordinatesReverseGeocode,
  resolveApproximateLocationForRequest,
};
