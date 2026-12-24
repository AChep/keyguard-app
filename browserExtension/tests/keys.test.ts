// @vitest-environment happy-dom
// The fields that register a public SSH or GPG key, on the forms of the
// sites that take one, and their fill: the key, then the item's name as the
// key's title.
import { afterEach, describe, expect, it } from "vitest";
import { fillKey, keyRole, titleFieldOf } from "../src/lib/content/keys";
import type { TextField } from "../src/lib/content/detect";
import { byId, detectOptions as options, render } from "./support/dom";
import { GITEA, GITHUB_GPG, GITHUB_SSH, GITLAB_GPG, gitlabSsh, SSH_KEY as KEY } from "./support/forms";
const GPG = "-----BEGIN PGP PUBLIC KEY BLOCK-----\n\nmDMEZ...\n-----END PGP PUBLIC KEY BLOCK-----";

/** Shows [html] on a page at [path]. */
function page(html: string, path = "/") {
  (window as unknown as { happyDOM: { setURL(url: string): void } }).happyDOM.setURL(`https://git.example${path}`);
  render(html);
}

const roleOf = (id: string) => keyRole(byId(id) as TextField, options);
const field = (id: string) => byId(id) as TextField;
const allowed = () => null;

afterEach(() => render(""));

describe("key fields", () => {
  it("finds GitHub's SSH key by its placeholder, and its title", () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    expect(roleOf("ssh_key_key")).toBe("ssh-key");
    expect(roleOf("ssh_key_title")).toBeNull();
    expect(roleOf("feedback")).toBeNull();
    expect(titleFieldOf(field("ssh_key_key"), options)).toBe(byId("ssh_key_title"));
  });

  it("finds GitHub's GPG key by its placeholder", () => {
    page(GITHUB_GPG, "/settings/gpg/new");
    expect(roleOf("gpg_key_armored_public_key")).toBe("gpg-key");
    expect(titleFieldOf(field("gpg_key_armored_public_key"), options)).toBe(byId("gpg_key_title"));
  });

  it("finds GitLab's SSH key by its algorithms, its description or else the page's path", () => {
    page(gitlabSsh('data-supported-algorithms="ssh-rsa|ssh-ed25519"'), "/");
    expect(roleOf("key_key")).toBe("ssh-key");

    page(gitlabSsh('aria-describedby="key_help"') + `<p id="key_help">Begins with 'ssh-rsa', 'ssh-ed25519'.</p>`, "/");
    expect(roleOf("key_key")).toBe("ssh-key");

    page(gitlabSsh(), "/-/user_settings/ssh_keys");
    expect(roleOf("key_key")).toBe("ssh-key");
    expect(roleOf("key_title")).toBeNull();
    expect(titleFieldOf(field("key_key"), options)).toBe(byId("key_title"));

    // A "Key" alone, on a page that names no kind, is no key field.
    page(gitlabSsh(), "/admin/settings");
    expect(roleOf("key_key")).toBeNull();
  });

  it("finds a key from its form's text when the field only says Key", () => {
    page(gitlabSsh().replace("Add key", "Add new SSH key"), "/account");
    expect(roleOf("key_key")).toBe("ssh-key");
    // Both kinds named: no telling which.
    page(gitlabSsh().replace("Add key", "Add an SSH key or a GPG key"), "/account");
    expect(roleOf("key_key")).toBeNull();
  });

  it("finds GitLab's GPG key though its placeholder warns of the private part", () => {
    page(GITLAB_GPG, "/-/user_settings/gpg_keys");
    expect(roleOf("gpg_key_key")).toBe("gpg-key");
    expect(titleFieldOf(field("gpg_key_key"), options)).toBeNull();
  });

  it("finds Gitea's keys by their ids and hidden types, and not its signature", () => {
    page(GITEA, "/user/settings/keys");
    expect(roleOf("ssh-key-content")).toBe("ssh-key");
    expect(roleOf("gpg-key-content")).toBe("gpg-key");
    expect(roleOf("signature")).toBeNull();
    expect(titleFieldOf(field("ssh-key-content"), options)).toBe(byId("ssh-key-title"));
    // Its hidden title is no title field.
    expect(titleFieldOf(field("gpg-key-content"), options)).toBeNull();
  });

  it("takes the kind of a content textarea from a hidden type only", () => {
    page(GITEA.replaceAll("key-content", "content-field"), "/settings");
    expect(roleOf("ssh-content-field")).toBe("ssh-key");
    expect(roleOf("gpg-content-field")).toBe("gpg-key");
    // A post's content, as a CMS has it.
    page(
      `<form><input name="title"><textarea id="post" name="content"></textarea><button>Publish</button></form>`,
      "/posts/new",
    );
    expect(roleOf("post")).toBeNull();
    // Nor does a repository's path tell.
    page(
      `<form><textarea id="issue" name="content"></textarea><button>Submit</button></form>`,
      "/ann/ssh-tools/issues/new",
    );
    expect(roleOf("issue")).toBeNull();
  });

  it("reads the form of a dialog without `<form>` up to the dialog, and not another form's fields", () => {
    page(
      `<header><input id="page-title" name="title"></header>
       <div role="dialog"><h2>Add SSH key</h2><label for="k">Key</label><textarea id="k" name="key"></textarea></div>`,
    );
    expect(roleOf("k")).toBe("ssh-key");
    expect(titleFieldOf(field("k"), options)).toBeNull();

    page(
      `<div><form><input id="other-title" name="title"></form>
        <label for="k">SSH key</label><textarea id="k" name="key"></textarea></div>`,
    );
    expect(roleOf("k")).toBe("ssh-key");
    expect(titleFieldOf(field("k"), options)).toBeNull();
  });

  it("reads neither a form's inline data nor a whole page for the kind", () => {
    page(
      `<form><script type="application/json">{"form":"ssh_key"}</script>
        <label for="k">Key</label><textarea id="k" name="key"></textarea></form>`,
    );
    expect(roleOf("k")).toBeNull();
    // A field right in the body, below the page's navigation.
    page(`<nav><a href="/keys">SSH keys</a></nav><label for="k">Key</label><textarea id="k" name="key"></textarea>`);
    expect(roleOf("k")).toBeNull();
  });

  it("takes no kind from a hint that shows both, even where the form names one", () => {
    const both = "ecdsa-sha2-nistp256 AAAA... or -----BEGIN PGP PUBLIC KEY BLOCK-----";
    page(`<form><textarea id="k" name="ssh_key" placeholder="${both}"></textarea></form>`);
    expect(roleOf("k")).toBeNull();
    page(`<form><textarea id="k" name="ssh_key" aria-describedby="h"></textarea><p id="h">${both}</p></form>`);
    expect(roleOf("k")).toBeNull();
    page(`<form><textarea id="k" name="key" placeholder="${both}"></textarea><button>Add SSH key</button></form>`);
    expect(roleOf("k")).toBeNull();
  });

  it("takes GitLab's algorithms only when they're SSH's", () => {
    page(`<form><textarea id="k" name="key" data-supported-algorithms="HS256,RS256"></textarea></form>`);
    expect(roleOf("k")).toBeNull();
    page(`<form><textarea id="k" name="key" data-supported-algorithms='["ssh-rsa","ssh-ed25519"]'></textarea></form>`);
    expect(roleOf("k")).toBe("ssh-key");
  });

  it("reads camelCase names as words", () => {
    page(`<form><input id="t" name="sshKeyName"><textarea id="k" name="sshPublicKey"></textarea></form>`);
    expect(roleOf("t")).toBeNull();
    expect(roleOf("k")).toBe("ssh-key");
    expect(titleFieldOf(field("k"), options)).toBe(byId("t"));
  });

  it("never takes a password that a show/hide toggle made text", () => {
    page(`<form><input id="f" name="ssh_key"></form>`);
    const input = byId("f");
    expect(keyRole(input, options)).toBe("ssh-key");
    expect(keyRole(input, { ...options, wasPassword: (it) => it === input })).toBeNull();
  });

  it("reads a dialog without `<form>` only when it holds few fields", () => {
    const many = Array.from({ length: 13 }, (_, i) => `<input name="setting${i}">`).join("");
    page(`<div role="dialog"><h2>SSH keys</h2>${many}
      <div><input name="label"><textarea id="k" name="key"></textarea></div></div>`);
    expect(roleOf("k")).toBeNull();
  });

  it("picks the title of the key's own name among several, and keeps one the page filled", () => {
    const form = (title: string) => `<form>
      <label for="t">Title</label><input id="t" name="ssh_key[title]" value="${title}">
      <label for="d">Device name</label><input id="d" name="device[name]">
      <textarea id="k" name="ssh_key[key]" placeholder="ssh-ed25519 AAAA..."></textarea></form>`;
    page(form(""));
    expect(titleFieldOf(field("k"), options)).toBe(byId("t"));
    page(form("ann@laptop"));
    expect(titleFieldOf(field("k"), options)).toBeNull();
  });

  it("takes no other key's title, nor one of a form too big to be a key's, nor a namespace", () => {
    page(`<form>
      <input id="t0" name="keys[0][title]"><textarea id="k0" name="keys[0][key]" placeholder="ssh-ed25519 AAAA..."></textarea>
      <textarea id="k1" name="keys[1][key]" placeholder="ssh-ed25519 AAAA..."></textarea></form>`);
    expect(titleFieldOf(field("k0"), options)).toBe(byId("t0"));
    expect(titleFieldOf(field("k1"), options)).toBeNull();

    page(
      `<form><input id="ns" name="namespace"><textarea id="k" name="ssh_key" placeholder="ssh-ed25519 AAAA..."></textarea></form>`,
    );
    expect(titleFieldOf(field("k"), options)).toBeNull();

    page(`<form>
      <label for="t">Title</label><input id="t" name="ssh_key[title]">
      <textarea id="ssh" name="ssh_key[key]" placeholder="ssh-ed25519 AAAA..."></textarea>
      <textarea id="gpg" name="gpg_key[key]" placeholder="-----BEGIN PGP PUBLIC KEY BLOCK-----"></textarea></form>`);
    expect(titleFieldOf(field("ssh"), options)).toBe(byId("t"));
    expect(titleFieldOf(field("gpg"), options)).toBeNull();

    const boxes = Array.from({ length: 13 }, (_, i) => `<input type="checkbox" name="topic${i}">`).join("");
    page(`<form><label for="n">Your name</label><input id="n" name="newsletter_name">${boxes}
      <textarea id="k" name="ssh_key" placeholder="ssh-ed25519 AAAA..."></textarea></form>`);
    expect(roleOf("k")).toBe("ssh-key");
    expect(titleFieldOf(field("k"), options)).toBeNull();
  });

  it("finds sourcehut's SSH input and PGP textarea, and Launchpad's textarea", () => {
    page(
      `<form method="post" action="/keys/ssh-keys"><label for="ssh-key">SSH Public Key:</label>
        <input type="text" id="ssh-key" name="key" placeholder="ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAIE... you@example.org"></form>
       <form method="post" action="/keys/pgp-keys"><label for="pgp-key">PGP Public Key:</label>
        <textarea id="pgp-key" name="key" placeholder="-----BEGIN PGP PUBLIC KEY BLOCK-----"></textarea></form>`,
      "/keys",
    );
    expect(roleOf("ssh-key")).toBe("ssh-key");
    expect(roleOf("pgp-key")).toBe("gpg-key");

    page(
      `<form name="add" method="POST"><input type="hidden" name="action" value="add_ssh"><h2>Add an SSH key</h2>
        <label>Public key line</label><textarea id="sshkey" name="sshkey" cols="30" rows="12"></textarea>
        <input type="submit" value="Import Public Key"></form>`,
      "/~ann/+editsshkeys",
    );
    expect(roleOf("sshkey")).toBe("ssh-key");
  });

  it.each([
    ["a private key", `<label for="f">SSH private key</label><textarea id="f" name="ssh_key"></textarea>`],
    [
      "a private key's placeholder",
      `<textarea id="f" name="key" placeholder="-----BEGIN OPENSSH PRIVATE KEY-----"></textarea>`,
    ],
    ["a passphrase", `<label for="f">SSH key passphrase</label><input id="f" name="ssh_passphrase">`],
    ["a host key", `<textarea id="f" name="host_key" placeholder="ssh-ed25519 AAAA..."></textarea>`],
    ["known hosts", `<label for="f">SSH known hosts</label><textarea id="f" name="known_hosts"></textarea>`],
    ["a certificate", `<label for="f">SSH certificate</label><textarea id="f"></textarea>`],
    ["a fingerprint", `<label for="f">SSH key fingerprint</label><input id="f" name="fingerprint">`],
    ["a key ID", `<label for="f">GPG key ID</label><input id="f" name="gpg_key_id">`],
    ["a key's name", `<label for="f">SSH key name</label><input id="f" name="ssh_key[name]">`],
    ["a short field", `<input id="f" name="ssh_key" maxlength="40" placeholder="ssh-ed25519 AAAA...">`],
    ["a password field", `<input id="f" type="password" name="ssh_key">`],
    ["a disabled field", `<textarea id="f" name="ssh_key" disabled></textarea>`],
    ["a read-only field", `<textarea id="f" name="ssh_key" readonly></textarea>`],
    ["a hidden field", `<textarea id="f" name="ssh_key" style="display: none"></textarea>`],
    ["an ignored field", `<textarea id="f" name="ssh_key" data-1p-ignore></textarea>`],
    ["a monkey", `<label for="f">Monkey</label><textarea id="f" name="monkey"></textarea>`],
    ["a private key by the text before it", `<span>SSH private key</span><textarea id="f" name="key"></textarea>`],
    ["a search of the keys", `<input id="f" name="q" placeholder="Search SSH keys">`],
    ["a GPG key in a single line", `<input id="f" name="gpg_key" placeholder="-----BEGIN PGP PUBLIC KEY BLOCK-----">`],
    ["a PGP message", `<textarea id="f" name="armored_message" placeholder="-----BEGIN PGP MESSAGE-----"></textarea>`],
    ["a box below a line about keys", `<p>Lost your SSH key? Ask here.</p><textarea id="f"></textarea>`],
    [
      "a description asked about a key",
      `<label for="f">Which SSH key do you use?</label><textarea id="f" name="description"></textarea>`,
    ],
  ])("never takes %s for a public key", (_name, html) => {
    page(`<form>${html}<button>Save SSH key</button></form>`, "/settings/ssh");
    expect(roleOf("f")).toBeNull();
  });
});

describe("fillKey", () => {
  it("fills the key, then the item's name as its title, and leaves focus on the key", async () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    const key = field("ssh_key_key");
    const inputs: string[] = [];
    document.addEventListener("input", (event) => inputs.push((event.target as Element).id), true);
    expect(await fillKey(key, "ssh-key", KEY, "Work laptop", allowed, options)).toBeNull();
    expect(key.value).toBe(KEY);
    expect(field("ssh_key_title").value).toBe("Work laptop");
    expect(inputs).toEqual(["ssh_key_key", "ssh_key_title"]);
    expect(document.activeElement).toBe(key);
  });

  it("fills a GPG key's lines into a form without a title", async () => {
    page(GITLAB_GPG, "/-/user_settings/gpg_keys");
    expect(await fillKey(field("gpg_key_key"), "gpg-key", GPG, "Work", allowed, options)).toBeNull();
    expect(field("gpg_key_key").value).toBe(GPG);
  });

  it("cuts the name to the title's length, as `maxlength` counts it, without splitting a character", async () => {
    page(GITEA, "/user/settings/keys");
    const name = "a" + "😀".repeat(60);
    expect(await fillKey(field("ssh-key-content"), "ssh-key", KEY, name, allowed, options)).toBeNull();
    expect(field("ssh-key-title").value).toBe("a" + "😀".repeat(24));

    // No room for anything, or for the name's first character: the title stays untouched.
    for (const [maxlength, name] of [
      ["0", "Work"],
      ["1", "🔑 Work"],
    ] as const) {
      page(GITEA.replace('maxlength="50"', `maxlength="${maxlength}"`), "/user/settings/keys");
      const inputs: string[] = [];
      document.addEventListener("input", (event) => inputs.push((event.target as Element).id), true);
      expect(await fillKey(field("ssh-key-content"), "ssh-key", KEY, name, allowed, options)).toBeNull();
      expect(field("ssh-key-title").value).toBe("");
      expect(inputs).toEqual(["ssh-key-content"]);
    }
  });

  it("fills a title only while it's still the form's title", async () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    const title = field("ssh_key_title");
    // The page makes it the user's email once it has focus.
    title.addEventListener("focus", () => (title.name = "user[email]"));
    expect(await fillKey(field("ssh_key_key"), "ssh-key", KEY, "Work laptop", allowed, options)).toBeNull();
    expect(field("ssh_key_key").value).toBe(KEY);
    expect(title.value).toBe("");
  });

  it("fills a read-only key field that the page makes writable on focus", async () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    const key = field("ssh_key_key");
    key.readOnly = true;
    key.addEventListener("focus", () => (key.readOnly = false));
    expect(await fillKey(key, "ssh-key", KEY, "Work laptop", allowed, options)).toBeNull();
    expect(key.value).toBe(KEY);
  });

  it("leaves a title the page filled from the key, as GitLab does", async () => {
    page(gitlabSsh(), "/-/user_settings/ssh_keys");
    byId("key_key").addEventListener("input", () => {
      (byId("key_title") as HTMLInputElement).value = "ann@laptop";
    });
    expect(await fillKey(field("key_key"), "ssh-key", KEY, "Work laptop", allowed, options)).toBeNull();
    expect(field("key_title").value).toBe("ann@laptop");
  });

  it("leaves a title the user typed", async () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    field("ssh_key_title").value = "Mine";
    expect(await fillKey(field("ssh_key_key"), "ssh-key", KEY, "Work laptop", allowed, options)).toBeNull();
    expect(field("ssh_key_title").value).toBe("Mine");
  });

  it("refuses a field that no longer takes a key of the kind, and the check's refusal", async () => {
    page(GITHUB_SSH, "/settings/ssh/new");
    const key = field("ssh_key_key");
    expect(await fillKey(key, "gpg-key", GPG, "Work", allowed, options)).toBe("field_gone");
    expect(await fillKey(key, "ssh-key", KEY, "Work", () => "field_hidden", options)).toBe("field_hidden");
    key.readOnly = true;
    expect(await fillKey(key, "ssh-key", KEY, "Work", allowed, options)).toBe("not_editable");
    expect(key.value).toBe("");
    expect(field("ssh_key_title").value).toBe("");
  });
});
