import {
  getCapacitorRuntime,
  isNativeCapacitorRuntime,
  type CapacitorHttpPlugin,
  type CapacitorHttpRequestOptions,
  type CapacitorRuntimeLike,
} from "./capacitorBridge";

const utf8Decoder = new TextDecoder();

export function uint8ArrayToBase64(bytes: Uint8Array): string {
  let binary = "";
  const chunkSize = 0x8000;
  for (let i = 0; i < bytes.length; i += chunkSize) {
    const slice = bytes.subarray(i, Math.min(i + chunkSize, bytes.length));
    binary += String.fromCharCode(...slice);
  }
  return btoa(binary);
}

export function base64ToUint8Array(base64: string): Uint8Array {
  const cleaned = base64.replace(/\s+/g, "");
  const binary = atob(cleaned);
  const bytes = new Uint8Array(binary.length);
  for (let i = 0; i < binary.length; i++) {
    bytes[i] = binary.charCodeAt(i);
  }
  return bytes;
}

function normalizeHeaders(
  headersInit: HeadersInit | undefined,
): Record<string, string> {
  const out: Record<string, string> = {};
  if (!headersInit) {
    return out;
  }
  if (headersInit instanceof Headers) {
    headersInit.forEach((value, key) => {
      out[key] = value;
    });
    return out;
  }
  if (Array.isArray(headersInit)) {
    for (const [key, value] of headersInit) {
      out[key] = value;
    }
    return out;
  }
  for (const [key, value] of Object.entries(headersInit)) {
    if (value !== undefined) {
      out[key] = value;
    }
  }
  return out;
}

function getHeaderCaseInsensitive(
  headers: Record<string, string>,
  target: string,
): string | undefined {
  const lower = target.toLowerCase();
  for (const [key, value] of Object.entries(headers)) {
    if (key.toLowerCase() === lower) {
      return value;
    }
  }
  return undefined;
}

async function encodeRequestBody(
  body: BodyInit | null | undefined,
): Promise<{
  data?: string;
  dataType?: CapacitorHttpRequestOptions["dataType"];
}> {
  if (body === undefined || body === null) {
    return {};
  }
  if (typeof body === "string") {
    return { data: body, dataType: "text" };
  }
  if (body instanceof Uint8Array) {
    return { data: uint8ArrayToBase64(body), dataType: "file" };
  }
  if (body instanceof ArrayBuffer) {
    return { data: uint8ArrayToBase64(new Uint8Array(body)), dataType: "file" };
  }
  if (ArrayBuffer.isView(body)) {
    const view = new Uint8Array(body.buffer, body.byteOffset, body.byteLength);
    return { data: uint8ArrayToBase64(view), dataType: "file" };
  }
  if (typeof Blob !== "undefined" && body instanceof Blob) {
    const buf = new Uint8Array(await body.arrayBuffer());
    return { data: uint8ArrayToBase64(buf), dataType: "file" };
  }
  if (body instanceof URLSearchParams) {
    return { data: body.toString(), dataType: "text" };
  }
  throw new TypeError("Unsupported request body type for CapacitorHttp adapter");
}

function toResponseBody(
  data: unknown,
  responseType: CapacitorHttpRequestOptions["responseType"],
  responseHeaders: Record<string, string>,
): BodyInit | null {
  if (data === undefined || data === null) {
    return null;
  }

  if (responseType === "arraybuffer") {
    if (typeof data === "string") {
      // Capacitor native Android/iOS returns base64 strings for responseType: "arraybuffer"
      const bytes = base64ToUint8Array(data);
      const copy = new Uint8Array(bytes.byteLength);
      copy.set(bytes);
      return copy;
    }
    if (data instanceof Uint8Array) {
      const copy = new Uint8Array(data.byteLength);
      copy.set(data);
      return copy;
    }
    if (data instanceof ArrayBuffer) {
      return new Uint8Array(data);
    }
  }

  if (typeof data === "string") {
    return data;
  }
  if (data instanceof Uint8Array) {
    return utf8Decoder.decode(data);
  }
  const ct = getHeaderCaseInsensitive(responseHeaders, "content-type") ?? "";
  if (ct.includes("application/json") || typeof data === "object") {
    return JSON.stringify(data);
  }
  return String(data);
}

/**
 * Wraps Capacitor's native `CapacitorHttp` plugin behind the standard `fetch`
 * signature so `BlossomBlobStore` (and future BYOK/Wahoo API connectors) bypass
 * browser CORS on iOS/Android while preserving byte-exact SHA-256 verification.
 */
export function createCapacitorHttpFetch(
  httpPlugin: CapacitorHttpPlugin,
): typeof fetch {
  return async (
    input: RequestInfo | URL,
    init?: RequestInit,
  ): Promise<Response> => {
    const url =
      typeof input === "string"
        ? input
        : input instanceof URL
          ? input.toString()
          : input.url;

    const method = (
      init?.method ??
      (typeof input !== "string" && !(input instanceof URL)
        ? input.method
        : "GET")
    ).toUpperCase();

    const headers = normalizeHeaders(init?.headers);
    const encodedBody = await encodeRequestBody(init?.body);

    // Binary GET requests (such as Blossom blob downloads) request raw arraybuffer bytes;
    // PUT/POST requests expect JSON or text descriptors (e.g. Blossom upload response).
    const responseType: CapacitorHttpRequestOptions["responseType"] =
      method === "GET" ? "arraybuffer" : "text";

    const requestOptions: CapacitorHttpRequestOptions = {
      url,
      method,
      headers,
      responseType,
    };
    if (encodedBody.data !== undefined) {
      requestOptions.data = encodedBody.data;
      requestOptions.dataType = encodedBody.dataType;
    }

    const nativeResponse = await httpPlugin.request(requestOptions);
    const status = nativeResponse.status;
    const responseHeaders = nativeResponse.headers ?? {};

    // HTTP 204 / 304 responses cannot carry a body in the Fetch Response constructor
    if (status === 204 || status === 304) {
      return new Response(null, {
        status,
        headers: responseHeaders,
      });
    }

    const body =
      status >= 200 && status < 300
        ? toResponseBody(nativeResponse.data, responseType, responseHeaders)
        : typeof nativeResponse.data === "string"
          ? nativeResponse.data
          : nativeResponse.data != null
            ? JSON.stringify(nativeResponse.data)
            : "";

    return new Response(body, {
      status,
      headers: responseHeaders,
    });
  };
}

/**
 * Selects the CORS-free native `CapacitorHttp` fetch wrapper when running inside
 * a Capacitor iOS/Android container, falling back cleanly to `globalThis.fetch`
 * on web PWAs and Node test environments.
 */
export function selectPlatformFetch(
  runtime: CapacitorRuntimeLike | null = getCapacitorRuntime(),
  fallbackFetch: typeof fetch = globalThis.fetch.bind(globalThis),
): typeof fetch {
  if (isNativeCapacitorRuntime(runtime) && runtime?.Plugins?.CapacitorHttp) {
    return createCapacitorHttpFetch(runtime.Plugins.CapacitorHttp);
  }
  return fallbackFetch;
}
