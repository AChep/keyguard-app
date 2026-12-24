import { visit } from 'unist-util-visit';
import { DOC_PLATFORMS, joinPlatformNames } from '../consts.ts';

// Callouts in the Starlight syntax, parsed by remark-directive:
//
//   :::note
//   Text.
//   :::
//
// Collapsed blocks use the same syntax, with the summary as the label and an
// optional description under it:
//
//   :::details[Summary]{description="One line about what's inside."}
//   Text.
//   :::
//
// Platform blocks are collapsed blocks for the listed platforms. The summary
// names the platforms unless a label is given, a description works as in
// collapsed blocks, and the docs layout opens the blocks for the visitor's
// platform:
//
//   :::platform{linux}
//   Text.
//   :::
//
//   :::platform[Flatpak]{linux}
//   Text.
//   :::
//
// Both kinds of block take an `#id`, such as `{linux #flatpak}`, which keeps
// the anchor of a heading the block replaced. The docs layout opens a block
// that the URL's fragment points to.
//
// Only `note`, `caution`, `details` and `platform` exist (see CONTRIBUTING.md);
// any other container fails the build. remark-directive also parses `:name`
// and `::name` inside ordinary text, such as "Settings:Developer", so those are
// put back as the text they were written as.
const CALLOUTS = {
  note: 'Note',
  caution: 'Caution',
};

// Attributes both kinds of collapsed block take besides their own.
const BLOCK_ATTRIBUTES = ['description', 'id'];

const blockProperties = (node, properties) =>
  node.attributes?.id ? { ...properties, id: node.attributes.id } : properties;

// Replaces the block's label with its summary: the label, or the fallback
// title, then the `description` attribute on a line of its own.
function addSummary(node, file, fallbackTitle) {
  const label = node.children[0]?.data?.directiveLabel ? node.children.shift() : undefined;
  const span = (className, children) => ({ type: 'paragraph', data: { hName: 'span', hProperties: { className: [className] } }, children });
  const children = [span('details-title', label?.children ?? fallbackTitle)];
  const description = node.attributes?.description;
  if (description !== undefined) {
    if (!description.trim()) file.fail(`Empty description on ":::${node.name}".`, node);
    children.push(span('details-description', [{ type: 'text', value: description.trim() }]));
  }
  node.children.unshift({ type: 'paragraph', data: { hName: 'summary' }, children });
}

// A devices icon (Lucide's monitor-smartphone) at the end of a platform
// block's summary. Stays hidden unless the docs layout marks the block as the
// visitor's platform.
function currentPlatformIcon() {
  const h = (tagName, properties, children = []) => ({ type: 'element', tagName, properties, children });
  const svg = h('svg', {
    viewBox: '0 0 24 24', fill: 'none', stroke: 'currentColor', strokeWidth: 2,
    strokeLinecap: 'round', strokeLinejoin: 'round', ariaHidden: 'true',
  }, [
    h('path', { d: 'M18 8V6a2 2 0 0 0-2-2H4a2 2 0 0 0-2 2v7a2 2 0 0 0 2 2h8' }),
    h('path', { d: 'M10 19v-3.96 3.15' }),
    h('path', { d: 'M7 19h5' }),
    h('rect', { width: 6, height: 10, x: 16, y: 12, rx: 2 }),
  ]);
  return {
    type: 'paragraph',
    data: {
      hName: 'span',
      hProperties: { className: ['details-current'], role: 'img', ariaLabel: 'Your platform', title: 'Your platform' },
      hChildren: [svg],
    },
    children: [],
  };
}

export default function remarkBlocks() {
  return (tree, file) => {
    visit(tree, (node, index, parent) => {
      if (node.type === 'containerDirective' && node.name === 'details') {
        const others = Object.keys(node.attributes ?? {}).filter((key) => !BLOCK_ATTRIBUTES.includes(key));
        if (!node.children[0]?.data?.directiveLabel || others.length > 0) {
          file.fail('Details take a summary label, an optional description and an optional id: ":::details[Summary]{#id description="Text"}".', node);
        }
        node.data = {
          hName: 'details',
          hProperties: blockProperties(node, { className: ['details'] }),
        };
        addSummary(node, file);
        return;
      }
      if (node.type === 'containerDirective' && node.name === 'platform') {
        const attributes = node.attributes ?? {};
        const ids = Object.keys(attributes).filter((key) => !BLOCK_ATTRIBUTES.includes(key));
        const unknown = ids.filter((id) => attributes[id] !== '' || !DOC_PLATFORMS.some((p) => p.id === id));
        if (ids.length === 0 || unknown.length > 0) {
          const known = DOC_PLATFORMS.map((p) => p.id).join(', ');
          file.fail(`Platform blocks take platform ids, from: ${known}, an optional description and an optional id. For example ":::platform{linux}".`, node);
        }
        const platforms = DOC_PLATFORMS.filter((p) => ids.includes(p.id));
        node.data = {
          hName: 'details',
          hProperties: blockProperties(node, { className: ['details', 'platform'], dataPlatforms: platforms.map((p) => p.id).join(' ') }),
        };
        addSummary(node, file, [{ type: 'text', value: joinPlatformNames(ids) }]);
        node.children[0].children.push(currentPlatformIcon());
        return;
      }
      if (node.type === 'containerDirective') {
        const title = CALLOUTS[node.name];
        if (!title) {
          file.fail(`Unknown callout ":::${node.name}". Use :::note, :::caution, :::details or :::platform.`, node);
        }
        if (node.children[0]?.data?.directiveLabel || Object.keys(node.attributes ?? {}).length > 0) {
          file.fail(`Callouts take no label or attributes: ":::${node.name}".`, node);
        }
        node.data = {
          hName: 'aside',
          hProperties: { className: ['callout', `callout-${node.name}`] },
        };
        node.children.unshift({
          type: 'paragraph',
          data: { hProperties: { className: ['callout-title'] } },
          children: [{ type: 'text', value: title }],
        });
        return;
      }
      if ((node.type === 'textDirective' || node.type === 'leafDirective') && parent && index !== undefined) {
        const source = String(file.value).slice(node.position.start.offset, node.position.end.offset);
        const text = { type: 'text', value: source };
        parent.children[index] = node.type === 'leafDirective' ? { type: 'paragraph', children: [text] } : text;
      }
    });
  };
}
