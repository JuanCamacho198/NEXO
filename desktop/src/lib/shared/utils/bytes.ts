/** `getFileBytes` answers with a raw ArrayBuffer; test stubs still answer with a number array. */
export const toBytes = (value: ArrayBuffer | ArrayLike<number>): Uint8Array =>
  value instanceof ArrayBuffer
    ? new Uint8Array(value)
    : value instanceof Uint8Array
      ? value
      : Uint8Array.from(value);
