/**
 * @format
 */

import 'react-native';
import React from 'react';
import App from '../App';

// Note: This is a smoke test - it just renders the initial screen.
import renderer, {act} from 'react-test-renderer';

it('renders correctly', async () => {
  let tree;
  await act(async () => {
    tree = renderer.create(<App />);
  });
  tree.unmount();
});
