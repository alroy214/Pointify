import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { deploymentPlan } from '../src/preview-deploy-plan.mjs';

try {
  const plan = deploymentPlan(process.argv.slice(2));
  if (!plan.execute) {
    console.log('Preview deployment plan only. No network calls.');
    console.log('Target: ' + plan.project + ' / (default) Firestore rules and indexes.');
    console.log('After reviewing Spark, current rules and the disabled community gate:');
    console.log('npm run deploy:preview -- --confirm ' + plan.project);
  } else {
    const cwd = fileURLToPath(new URL('../', import.meta.url));
    const cli = fileURLToPath(new URL('../node_modules/firebase-tools/lib/bin/firebase.js', import.meta.url));
    const result = spawnSync(process.execPath, [cli, ...plan.args], { cwd, stdio: 'inherit' });
    if (result.error) throw result.error;
    process.exitCode = result.status ?? 1;
  }
} catch (error) {
  console.error(error.message);
  process.exitCode = 1;
}
