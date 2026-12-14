import type { APIRoute } from 'astro';
import { parseDocument } from 'yaml';
import compose from '../../../../relay/docker-compose.yml?raw';
import turnTemplate from '../../../../relay/coturn/turnserver.conf.template?raw';

// Package the relay's deployment files for readers without a source checkout.
export const GET: APIRoute = () => {
  const doc = parseDocument(compose);
  doc.deleteIn(['services', 'relay', 'build']);
  doc.setIn(['services', 'relay', 'image'], 'ghcr.io/achep/keyguard-relay:latest');

  // Keep the placeholders literal until coturn's entrypoint renders the template.
  doc.deleteIn(['services', 'coturn', 'volumes']);
  doc.setIn(['services', 'coturn', 'configs'], [
    { source: 'turnserver', target: '/etc/coturn/turnserver.conf.template' },
  ]);
  doc.set('configs', { turnserver: { content: turnTemplate.replaceAll('$', () => '$$') } });

  return new Response(doc.toString({ lineWidth: 0 }), {
    headers: { 'Content-Type': 'application/yaml' },
  });
};
