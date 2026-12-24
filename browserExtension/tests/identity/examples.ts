// Reduced by hand from public examples. Keep field order, label associations,
// name/id differences and adjacent non-identity fields. Options are abbreviated.
import type { IdentityRole } from "../../src/lib/protocol/identityFields";

interface Example {
  source: string;
  html: string;
  // Detected roles mapped to destination IDs and test answers, in document order.
  fields: Partial<Record<IdentityRole, [id: string, value: string]>>;
}

export const examples: Example[] = [
  {
    source: "https://design-system.service.gov.uk/patterns/addresses/multiple/",
    html: `<fieldset><legend><h1>What is your address?</h1></legend>
      <div><label for="address-line-1">Address line 1</label>
      <input id="address-line-1" name="addressLine1" autocomplete="address-line1"></div>
      <div><label for="address-line-2">Address line 2 (optional)</label>
      <input id="address-line-2" name="addressLine2" autocomplete="address-line2"></div>
      <div><label for="address-town">Town or city</label>
      <input id="address-town" name="addressTown" autocomplete="address-level2"></div>
      <div><label for="address-county">County (optional)</label>
      <input id="address-county" name="addressCounty"></div>
      <div><label for="address-postcode">Postcode</label>
      <input id="address-postcode" name="addressPostcode" autocomplete="postal-code"></div></fieldset>`,
    fields: {
      "address-line1": ["address-line-1", "10 Example Street"],
      "address-line2": ["address-line-2", "Unit 4"],
      "address-level2": ["address-town", "London"],
      "postal-code": ["address-postcode", "SW1A 1AA"],
    },
  },
  {
    source: "https://design-system.service.gov.uk/patterns/addresses/textarea/",
    html: `<h1><label for="address">What is your address?</label></h1>
      <textarea id="address" name="address" autocomplete="street-address"></textarea>`,
    // An isolated address field is below the section threshold.
    fields: {},
  },
  {
    source: "https://designsystem.digital.gov/templates/form-templates/address-form/",
    html: `<form role="search"><input type="search" name="query" id="query-mobile"></form>
      <form><fieldset><legend>Mailing address</legend>
      <label for="mailing-address-1">Street address</label><input id="mailing-address-1" name="mailing-address-1">
      <label for="mailing-address-2">Street address line 2</label><input id="mailing-address-2" name="mailing-address-2">
      <label for="city">City *</label><input id="city" name="city">
      <label for="state">State, territory, or military post *</label>
      <select id="state" name="state"><option value="">- Select -</option><option value="AK">AK - Alaska</option></select>
      <label for="zip">ZIP code</label><input id="zip" name="zip">
      <label for="urbanization">Urbanization (Puerto Rico only)</label><input id="urbanization" name="urbanization">
      </fieldset></form>`,
    fields: {
      "address-line1": ["mailing-address-1", "10 Example Street"],
      "address-line2": ["mailing-address-2", "Unit 4"],
      "address-level2": ["city", "Juneau"],
      "address-level1": ["state", "AK"],
      "postal-code": ["zip", "99801"],
    },
  },
  {
    source: "https://getbootstrap.com/docs/5.3/examples/checkout/",
    html: `<form><input placeholder="Promo code"></form>
      <h4>Billing address</h4><form>
      <div><label for="firstName">First name</label><input id="firstName"></div>
      <div><label for="lastName">Last name</label><input id="lastName"></div>
      <div><label for="username">Username</label><input id="username" placeholder="Username"></div>
      <div><label for="email">Email (Optional)</label><input type="email" id="email" placeholder="you@example.com"></div>
      <div><label for="address">Address</label><input id="address" placeholder="1234 Main St"></div>
      <div><label for="address2">Address 2 (Optional)</label><input id="address2" placeholder="Apartment or suite"></div>
      <div><label for="country">Country</label><select id="country"><option value="">Choose...</option><option>United States</option></select></div>
      <div><label for="state">State</label><select id="state"><option value="">Choose...</option><option>California</option></select></div>
      <div><label for="zip">Zip</label><input id="zip"></div>
      <input type="checkbox" id="same-address"><input type="checkbox" id="save-info">
      <h4>Payment</h4><input type="radio" name="paymentMethod" id="credit">
      <label for="cc-name">Name on card</label><input id="cc-name">
      <label for="cc-number">Credit card number</label><input id="cc-number">
      <label for="cc-expiration">Expiration</label><input id="cc-expiration">
      <label for="cc-cvv">CVV</label><input id="cc-cvv"></form>`,
    fields: {
      email: ["email", "test@example.test"],
      "address-line1": ["address", "10 Example Street"],
      "address-line2": ["address2", "Unit 4"],
      "country-name": ["country", "United States"],
      "address-level1": ["state", "California"],
      "postal-code": ["zip", "90210"],
    },
  },
];
