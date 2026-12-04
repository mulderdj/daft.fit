export class HashMismatchError extends Error {
  public readonly expected: string;
  public readonly actual: string;

  constructor(expected: string, actual: string, context = "Blob hash verification") {
    super(`${context} failed: expected SHA-256 ${expected}, got ${actual}`);
    this.name = "HashMismatchError";
    this.expected = expected;
    this.actual = actual;
  }
}

export class BlossomHttpError extends Error {
  public readonly status: number;
  public readonly url: string;
  public readonly bodySnippet: string;

  constructor(status: number, url: string, bodySnippet: string) {
    super(`Blossom HTTP ${status} for ${url}: ${bodySnippet}`);
    this.name = "BlossomHttpError";
    this.status = status;
    this.url = url;
    this.bodySnippet = bodySnippet;
  }
}
