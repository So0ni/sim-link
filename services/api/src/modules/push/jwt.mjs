import { Buffer } from "node:buffer";
import { sign } from "node:crypto";

const encode = (obj) => Buffer.from(JSON.stringify(obj)).toString("base64url");

export function bearer(header, claims, key) {
  const input = encode(header) + "." + encode(claims);
  // Workers accepts PEM here, but not Node's nested {key: KeyObject} form.
  const signature = sign("sha256", Buffer.from(input), {
    key: key.export({ type: "pkcs8", format: "pem" }),
    dsaEncoding: "ieee-p1363",
  });
  return input + "." + signature.toString("base64url");
}
