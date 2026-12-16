import { copyFileSync } from 'node:fs';
import { join } from 'node:path';
import { IOSConfig, withXcodeProject, type ConfigPlugin } from 'expo/config-plugins.js';

const withTestRingtone: ConfigPlugin = (config) => withXcodeProject(config, (config) => {
  const root = config.modRequest.projectRoot;
  copyFileSync(join(root, 'assets/test_ring.caf'), join(config.modRequest.platformProjectRoot, 'test_ring.caf'));
  IOSConfig.XcodeUtils.addResourceFileToGroup({ filepath: 'test_ring.caf', groupName: config.modRequest.projectName ?? 'RNLokalCalling',
    project: config.modResults, isBuildFile: true });
  return config;
});

export default withTestRingtone;
