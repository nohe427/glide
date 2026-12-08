(() => {
    const path = require("path");

    config.set({
        files: (config.files || []).concat([
            {
                pattern: path.join(__dirname, "kotlin/live-assets/**/*"),
                included: false,
                served: true,
                watched: false,
                nocache: false
            }
        ]),
        proxies: Object.assign({}, config.proxies || {}, {
            "/live-assets/": "/base/kotlin/live-assets/"
        })
    });
})();
