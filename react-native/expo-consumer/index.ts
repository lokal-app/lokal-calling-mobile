import { registerRootComponent } from 'expo';

// First: the SDK's providers and push reporting, which a push needs even when no screen opens.
import './src/sdk/CallingSetup';
import './src/push/SimulatedPush';
import App from './src/App';

registerRootComponent(App);
