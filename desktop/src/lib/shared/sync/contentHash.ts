export const computeContentHash = async (bytes: ArrayLike<number>): Promise<string> => {
  const view = bytes instanceof Uint8Array ? bytes : Uint8Array.from(bytes);
  const digest = await crypto.subtle.digest('SHA-256', view as Uint8Array<ArrayBuffer>);
  const hex = Array.from(new Uint8Array(digest))
    .map((b) => b.toString(16).padStart(2, '0'))
    .join('');
  return `sha256:${hex}`;
};
