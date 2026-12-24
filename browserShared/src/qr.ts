import { encode } from "uqr";

/** Use the same error correction for both invitation profiles. */
export function invitationMatrix(invitation: string) {
  return encode(invitation, { ecc: "M" }).data;
}
