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

Run `npm run build` followed by `npm run test:docbot`. These checks use the built
OLS frontend with controlled API and DocBot responses; no running backend is
needed. They cover top-level configuration and conversation persistence, one or
two cross-origin iframes, embedded navigation/reload, and opening a separate tab.

As with the other browser checks, Playwright must be available. Set
`PLAYWRIGHT_MODULE` to an external Playwright package directory if it is not
installed locally, and optionally set `CHROMIUM_PATH` to a Chromium executable.
