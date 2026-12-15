import { detectionCases } from "./detection.ts";
import { localCases } from "./cases.ts";
import { additionalCases } from "./expansion.ts";
import { hostedCases } from "./hosted.ts";
import { merchantVariants } from "./merchantVariants.ts";
import { merchantCases } from "./merchants.ts";
import { frameCases, providerCases } from "./providers.ts";
import { internationalCases } from "./international.ts";
import { variations } from "./variations.ts";
import { securityCodeCases } from "./securityCodes.ts";
import { identifierCases } from "./identifiers.ts";

export const developmentCases = [
  ...localCases,
  ...detectionCases,
  ...securityCodeCases,
  ...identifierCases,
  ...additionalCases,
  ...hostedCases,
  ...providerCases,
  ...frameCases,
  ...merchantCases,
  ...merchantVariants,
  ...internationalCases,
  ...variations,
];
