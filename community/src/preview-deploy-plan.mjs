export const PREVIEW_PROJECT = 'pointify-community-preview';
export function deploymentPlan(args) {
  if (args.length === 0) return { execute: false, project: PREVIEW_PROJECT };
  if (args.length !== 2 || args[0] !== '--confirm' || args[1] !== PREVIEW_PROJECT) {
    throw new Error('Refusing deployment: only --confirm pointify-community-preview is accepted.');
  }
  return {
    execute: true,
    project: PREVIEW_PROJECT,
    args: ['deploy', '--only', 'firestore', '--project', PREVIEW_PROJECT, '--config', 'firebase.json'],
  };
}
