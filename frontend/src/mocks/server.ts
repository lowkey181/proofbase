import { setupServer } from 'msw/node';
import { handlers } from './handlers';

/** Node-side MSW server used by the contract tests (same handlers as the browser mock). */
export const server = setupServer(...handlers);
