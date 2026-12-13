import {LegacyPreviewDeletionDisabled,parseAdminArgs,runAdmin} from './admin-local-lib.mjs';
try {
  const args=process.argv.slice(2);
  let result;
  if(['inspect-report','moderate'].includes(args[1])){
    const {parseModerationArgs,runModeration}=await import('./admin-local-moderation.mjs');
    result=await runModeration(parseModerationArgs(args));
  } else {
    result=await runAdmin(parseAdminArgs(args));
  }
  console.log(JSON.stringify(result,null,2));
} catch(e) {
  // Do not print SDK responses, tokens, email addresses, or document contents.
  console.error(e instanceof LegacyPreviewDeletionDisabled ? e.message
    : 'Admin operation stopped; review permissions, maintenance switches and prior steps.');
  process.exitCode=1;
}
