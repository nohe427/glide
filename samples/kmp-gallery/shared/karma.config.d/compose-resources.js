const path = require("path");

config.set({
    files: (config.files || []).concat([
        {
            pattern: path.join(__dirname, "kotlin/composeResources/**/*"),
            included: false,
            served: true,
            watched: false,
            nocache: false
        }
    ]),
    proxies: Object.assign({}, config.proxies || {}, {
        "/composeResources/": "/base/kotlin/composeResources/"
    })
});
