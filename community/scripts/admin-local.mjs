import {parseAdminArgs,runAdmin} from './admin-local-lib.mjs';
import {parseModerationArgs,runModeration} from './admin-local-moderation.mjs';
try {
  const args=process.argv.slice(2);
  const result=['inspect-report','moderate'].includes(args[1])
    ? await runModeration(parseModerationArgs(args))
    : await runAdmin(parseAdminArgs(args));
  console.log(JSON.stringify(result,null,2));
} catch(e) {
  // Do not print SDK responses, tokens, email addresses, or document contents.
  console.error('Admin operation stopped; review permissions, maintenance switches and prior steps.');
  process.exitCode=1;
}
