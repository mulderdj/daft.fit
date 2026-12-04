export type FitParseErrorCode =
  | "EMPTY_INPUT"
  | "NOT_FIT"
  | "INTEGRITY_FAILED"
  | "DECODE_FAILED"
  | "NO_RECORDS";

export class FitParseError extends Error {
  public readonly code: FitParseErrorCode;

  constructor(code: FitParseErrorCode, message: string) {
    super(message);
    this.name = "FitParseError";
    this.code = code;
  }
}

export class RedactionEmptyError extends Error {
  constructor(message = "All activity records were removed by privacy redaction") {
    super(message);
    this.name = "RedactionEmptyError";
  }
}
