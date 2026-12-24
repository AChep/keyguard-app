import { classificationCases } from "./classification.ts";
import { detectionCases } from "./detection.ts";
import { localCases } from "./cases.ts";
import { additionalCases } from "./expansion.ts";
import { hostedCases } from "./hosted.ts";
import { merchantVariants } from "./merchantVariants.ts";
import { siteFixtures } from "./siteFixtures.ts";
import { checkoutLayouts } from "./checkoutLayouts.ts";
import { duckDuckGoHosted } from "./duckDuckGoHosted.ts";
import { duckDuckGoCases } from "./duckDuckGo.ts";
import { merchantCases } from "./merchants.ts";
import { frameCases, providerCases } from "./providers.ts";
import { internationalCases } from "./international.ts";
import { variations } from "./variations.ts";
import { securityCodeCases } from "./securityCodes.ts";
import { identifierCases } from "./identifiers.ts";
import { expiryFormats } from "./expiryFormats.ts";
import { localizedLayouts } from "./localizedLayouts.ts";
import { cardDetails } from "./cardDetails.ts";
import { fieldStates } from "./fieldStates.ts";
import { fieldContext } from "./fieldContext.ts";
import { hostedDetails } from "./hostedDetails.ts";
import { paymentWidgets } from "./paymentWidgets.ts";
import { changingForms } from "./changingForms.ts";
import { fieldLabels } from "./fieldLabels.ts";
import { storefronts } from "./storefronts.ts";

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
  ...duckDuckGoCases,
  ...duckDuckGoHosted,
  ...checkoutLayouts,
  ...siteFixtures,
  ...merchantVariants,
  ...internationalCases,
  ...variations,
  ...expiryFormats,
  ...localizedLayouts,
  ...cardDetails,
  ...fieldStates,
  ...fieldContext,
  ...hostedDetails,
  ...paymentWidgets,
  ...changingForms,
  ...fieldLabels,
  ...storefronts,
  ...classificationCases,
];
