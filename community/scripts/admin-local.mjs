import {parseAdminArgs,runAdmin} from './admin-local-lib.mjs';
try {
  const plan=parseAdminArgs(process.argv.slice(2));
  console.log(JSON.stringify(await runAdmin(plan),null,2));
} catch(e) {
  // Do not print SDK responses, tokens, email addresses, or document contents.
  console.error('Admin operation stopped; review permissions, maintenance switches and prior steps.');
  process.exitCode=1;
}
