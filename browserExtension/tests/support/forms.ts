// Labeled forms for the field classifiers: the key forms of the sites that
// take a public key, and login forms. Each labeled form names the role of
// its fields by id; every other text field of it has none.
import type { FieldRole } from "../../src/lib/page/messages";

/** A public SSH key, as a key item holds it. */
export const SSH_KEY = "ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIOMqqnkVzrm0SdG6UOoqKLsabgH5C9okWi0dh2l9GKJl ann@laptop";

export interface LabeledForm {
  id: string;
  url: string;
  html: string;
  roles: Readonly<Record<string, FieldRole>>;
}

// As the sites' pages have them, trimmed to the form.
export const GITHUB_SSH = `<form action="/settings/ssh" method="post">
  <input type="hidden" name="authenticity_token" value="x">
  <label for="ssh_key_title">Title</label>
  <input id="ssh_key_title" class="form-control" type="text" name="ssh_key[title]">
  <label for="ssh_key_key_type">Key type</label>
  <select name="ssh_key[key_type]" id="ssh_key_key_type"><option value="authentication_key">Authentication Key</option></select>
  <label for="ssh_key_key">Key</label>
  <textarea id="ssh_key_key" name="ssh_key[key]" placeholder="Begins with 'ssh-rsa', 'ecdsa-sha2-nistp256', 'ecdsa-sha2-nistp384', 'ecdsa-sha2-nistp521', 'ssh-ed25519', 'sk-ecdsa-sha2-nistp256@openssh.com', or 'sk-ssh-ed25519@openssh.com'"></textarea>
  <button type="submit">Add SSH key</button>
</form>
<textarea name="feedback" id="feedback"></textarea>`;

export const GITHUB_GPG = `<form action="/settings/gpg" method="post">
  <label for="gpg_key_title">Title</label>
  <input id="gpg_key_title" type="text" name="gpg_key[title]">
  <label for="gpg_key_armored_public_key">Key</label>
  <textarea id="gpg_key_armored_public_key" name="gpg_key[armored_public_key]" placeholder="Begins with '-----BEGIN PGP PUBLIC KEY BLOCK-----'"></textarea>
  <button type="submit">Add GPG key</button>
</form>`;

/** GitLab's: no placeholder; [extra] on the key's textarea. */
export const gitlabSsh = (extra = "") => `<form id="new_key" action="/-/user_settings/ssh_keys" method="post">
  <input type="hidden" name="authenticity_token" value="x">
  <label for="key_key">Key</label>
  <textarea id="key_key" name="key[key]" rows="8" ${extra}></textarea>
  <label for="key_title">Title</label>
  <input id="key_title" type="text" name="key[title]" placeholder="Example: MacBook key">
  <select id="key_usage_type" name="key[usage_type]"><option>Authentication &amp; Signing</option></select>
  <input id="key_expires_at" type="date" name="key[expires_at]">
  <button type="submit">Add key</button>
</form>`;

export const GITLAB_GPG = `<form action="/-/user_settings/gpg_keys" method="post">
  <label for="gpg_key_key">Key</label>
  <textarea id="gpg_key_key" name="gpg_key[key]" placeholder="Don't paste the private part of the GPG key. Paste the public part which begins with '-----BEGIN PGP PUBLIC KEY BLOCK-----'."></textarea>
  <button type="submit">Add key</button>
</form>`;

export const GITEA = `<form action="/user/settings/keys" method="post">
  <input type="hidden" name="_csrf" value="x">
  <input type="hidden" name="type" value="ssh">
  <label for="ssh-key-title">Key Name</label>
  <input id="ssh-key-title" name="title" maxlength="50">
  <label for="ssh-key-content">Content</label>
  <textarea id="ssh-key-content" name="content" placeholder="Begins with 'ssh-', 'ecdsa-', or 'sk-'"></textarea>
  <button>Add Key</button>
</form>
<form action="/user/settings/keys" method="post">
  <input type="hidden" name="type" value="gpg">
  <input type="hidden" name="title" value="none">
  <label for="gpg-key-content">Content</label>
  <textarea id="gpg-key-content" name="content"></textarea>
  <button>Add Key</button>
</form>
<form action="/user/settings/keys" method="post">
  <input type="hidden" name="type" value="verify_gpg">
  <label for="signature">Signature</label>
  <textarea id="signature" name="signature" placeholder="-----BEGIN PGP SIGNATURE-----"></textarea>
</form>`;

/** The key forms above, where the sites have them, and others like them. */
export const keyForms: LabeledForm[] = [
  {
    id: "github-ssh",
    url: "https://git.example/settings/ssh/new",
    html: GITHUB_SSH,
    roles: { ssh_key_key: "ssh-key" },
  },
  {
    id: "github-gpg",
    url: "https://git.example/settings/gpg/new",
    html: GITHUB_GPG,
    roles: { gpg_key_armored_public_key: "gpg-key" },
  },
  {
    id: "gitlab-ssh",
    url: "https://git.example/-/user_settings/ssh_keys",
    html: gitlabSsh(),
    roles: { key_key: "ssh-key" },
  },
  {
    id: "gitlab-gpg",
    url: "https://git.example/-/user_settings/gpg_keys",
    html: GITLAB_GPG,
    roles: { gpg_key_key: "gpg-key" },
  },
  {
    id: "gitea",
    url: "https://git.example/user/settings/keys",
    html: GITEA,
    roles: { "ssh-key-content": "ssh-key", "gpg-key-content": "gpg-key" },
  },
  {
    id: "dialog",
    url: "https://git.example/",
    html: `<header><input id="page-title" name="title"></header>
      <div role="dialog"><h2>Add SSH key</h2><label for="k">Key</label><textarea id="k" name="key"></textarea></div>`,
    roles: { k: "ssh-key" },
  },
  {
    // A self-hosted forge's sign-up, with the key in a single line.
    id: "sign-up",
    url: "https://git.example/join",
    html: `<form action="/join" method="post">
      <label for="username">Username</label><input id="username" name="username">
      <label for="ssh_key">SSH public key</label><input id="ssh_key" name="ssh_key">
      <label for="password">Password</label><input id="password" name="password" type="password">
      <label for="confirm">Confirm password</label><input id="confirm" name="password_confirmation" type="password">
      <button>Create account</button>
    </form>`,
    roles: { username: "username", ssh_key: "ssh-key", password: "new-password", confirm: "new-password" },
  },
  {
    id: "post",
    url: "https://git.example/posts/new",
    html: `<form><input id="title" name="title"><textarea id="post" name="content"></textarea><button>Publish</button></form>`,
    roles: {},
  },
];

const boxes = (prefix: string, count: number) =>
  Array.from(
    { length: count },
    (_, i) => `<span><input id="${prefix}${i + 1}" maxlength="1" inputmode="numeric"></span>`,
  ).join("");

/** Login, sign-up, password and one-time code forms, as ../detect.test.ts has them. */
export const loginForms: LabeledForm[] = [
  {
    id: "login",
    url: "https://login.test/session",
    html: `<form action="/session">
      <label for="email">Email</label><input id="email" name="email" type="email">
      <input id="password" name="password" type="password">
      <input id="remember" type="checkbox"><label for="remember">Remember me</label>
      <button>Sign in</button>
    </form>`,
    roles: { email: "username", password: "current-password" },
  },
  {
    id: "nickname",
    url: "https://login.test/",
    html: `<form><input id="search" name="q" type="search"><input id="nick" name="nick" type="text"><input id="pass" type="password"></form>`,
    roles: { nick: "username", pass: "current-password" },
  },
  {
    id: "tokens",
    url: "https://login.test/",
    html: `<form>
      <input id="user" name="field1" autocomplete="section-login username webauthn">
      <input id="other" name="field2">
      <input id="pass" name="field3" type="password" autocomplete="current-password">
    </form>`,
    roles: { user: "username", pass: "current-password" },
  },
  {
    id: "username-step",
    url: "https://login.test/",
    html: `<form><input id="identifier" name="identifier" type="text" autocomplete="username"><button>Next</button></form>`,
    roles: { identifier: "username" },
  },
  {
    id: "password-step",
    url: "https://login.test/",
    html: `<form><input id="pass" type="password" autocomplete="current-password"></form>`,
    roles: { pass: "current-password" },
  },
  {
    id: "newsletter-and-contact",
    url: "https://login.test/",
    html: `<form><input id="subscribe" name="email" type="email" placeholder="Subscribe to our newsletter"></form>
      <form>
        <input id="name" name="name"><input id="mail" name="email" type="email">
        <input id="company" name="company"><input id="phone" name="phone" type="tel">
        <textarea id="message" name="message"></textarea>
      </form>`,
    roles: {},
  },
  {
    id: "sign-up",
    url: "https://login.test/join",
    html: `<form>
      <input id="username" name="username" autocomplete="username">
      <input id="email" name="email" type="email" autocomplete="email">
      <input id="password" name="password" type="password">
      <input id="confirm" name="password_confirmation" type="password">
    </form>`,
    roles: { username: "username", email: "email", password: "new-password", confirm: "new-password" },
  },
  {
    id: "change-password",
    url: "https://login.test/settings",
    html: `<form><input id="old" type="password" name="oldPassword"><input id="new" type="password" name="newPassword"></form>`,
    roles: { old: "current-password", new: "new-password" },
  },
  {
    id: "login-beside-card-code",
    url: "https://login.test/",
    html: `<form><input id="security" placeholder="Security code" maxlength="4"></form>
      <form><input id="login" autocomplete="username"><input id="card" type="password" autocomplete="cc-csc">
        <input id="password" type="password"><input id="otp" autocomplete="one-time-code" placeholder="Security code"></form>`,
    roles: { security: "otp", login: "username", card: "card", password: "current-password", otp: "otp" },
  },
  {
    id: "one-time-codes",
    url: "https://login.test/",
    html: `<form><input id="code" name="code" inputmode="numeric" maxlength="6"></form>
      <form><input id="otc" autocomplete="one-time-code"></form>
      <form><input id="totp" name="totp_token"></form>
      <form><input id="promo" name="promo_code"></form>`,
    roles: { code: "otp", otc: "otp", totp: "otp" },
  },
  {
    id: "code-boxes",
    url: "https://login.test/",
    html: `<form><div>${boxes("d", 6)}</div><input id="trust" type="checkbox"></form>`,
    roles: { d1: "otp", d2: "otp", d3: "otp", d4: "otp", d5: "otp", d6: "otp" },
  },
  {
    id: "hidden-and-disabled",
    url: "https://login.test/",
    html: `<form>
      <input id="honeypot" name="username" style="display:none">
      <input id="locked" name="login" disabled>
      <input id="user" name="user">
      <input id="csrf" type="hidden" name="csrf">
      <input id="pass" type="password">
      <input id="ghost" type="password" style="display:none">
    </form>`,
    roles: { user: "username", pass: "current-password" },
  },
  {
    // Keeper's, which marks every field new-password.
    id: "keeper",
    url: "https://login.test/vault",
    html: `<form>
      <div><div class="InputText"><div class="labelWrap">Email</div><div class="inputWrap"><input id="email" type="text" placeholder="Email Address" autocomplete="new-password"></div></div></div>
      <div><input type="checkbox" id="remember" name="remember"><label for="remember">Remember Email</label></div>
    </form>`,
    roles: { email: "username" },
  },
  {
    id: "codes-marked-new-password",
    url: "https://login.test/",
    html: `<form><input id="code" name="code" inputmode="numeric" autocomplete="new-password"></form>
      <form><div>Two-factor code</div><div><input id="labelled" type="text" autocomplete="new-password"></div></form>`,
    roles: { code: "otp", labelled: "otp" },
  },
  {
    // Card codes that look like one-time codes.
    id: "card-codes",
    url: "https://login.test/checkout",
    html: `<form><input id="c1" name="verification_value" placeholder="Security code" autocomplete="cc-csc" inputmode="numeric" maxlength="4"></form>
      <form><input id="c2" type="password" autocomplete="section-checkout billing CC-CSC"></form>
      <form><input id="c3" name="cvc" aria-label="Security code"></form>
      <form><input id="c4" name="code" inputmode="numeric" placeholder="CVV2"></form>
      <form><input id="c5" placeholder="Card verification code"></form>`,
    roles: { c1: "card", c2: "card", c3: "card", c4: "card", c5: "card" },
  },
];
