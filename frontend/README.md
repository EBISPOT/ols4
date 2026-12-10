## Development: Running OLS4 frontend locally

This will require NPM.

Inside the frontend directory, you can run the following commands:


    npm install

This downloads dependencies defined in the project and generates a `node_modules` folder with the installed dependencies.


    npm start

This runs the app in the development mode.
Open [http://localhost:3000/](http://localhost:3000/) to view it in the browser.
The page will reload if you make edits.
You will also see any lint errors in the console.


    npm run build

This builds the app for production to the `build` folder.
It correctly bundles React in production mode and optimizes the build for the best performance.

## DocBot browser regression checks

From the frontend directory, install the development dependencies and Playwright's
Chromium browser, then build and run the tests:

```sh
npm ci
npx playwright install chromium
npm run build
npm run test:docbot
```

Playwright is a development dependency. The browser installation is needed once
per Playwright version. On Linux, if browser system libraries are missing, use
`npx playwright install --with-deps chromium` to install them too.

These checks use the built OLS frontend with controlled API and DocBot responses;
no running backend is needed. They cover top-level configuration and conversation
persistence, one or two cross-origin iframes, embedded navigation/reload, and
opening a separate tab.

Optionally set `CHROMIUM_PATH` to an existing Chromium executable instead of
downloading one. `PLAYWRIGHT_MODULE` remains available to override the local
Playwright package with an external installation.
