// Haven: from Haven Desktop's res/webxdc-sandbox/runtime.js (shim, served as webxdc.js), unchanged but for __XDC_META__.
(function () {
        "use strict";
        var meta = __XDC_META__;
        var listener = null;
        var waiting = [];
        var realtime = null;
        function post(message) {
            message.token = meta.token;
            window.parent.postMessage(message, meta.parentOrigin);
        }
        window.addEventListener("message", function (event) {
            if (event.source !== window.parent || event.origin !== meta.parentOrigin) return;
            var data = event.data;
            if (!data || data.token !== meta.token) return;
            if (data.type === "xdc.updates" && listener) {
                data.updates.forEach(function (update) {
                    try { listener(update); } catch (e) { console.error(e); }
                });
            } else if (data.type === "xdc.realtime" && realtime && realtime.listener && data.data instanceof Uint8Array) {
                try { realtime.listener(data.data); } catch (e) { console.error(e); }
            } else if (data.type === "xdc.realtimeUnavailable") {
                console.warn("webxdc: realtime isn't available in this room");
            } else if (data.type === "xdc.listening") {
                var done = waiting;
                waiting = [];
                done.forEach(function (resolve) { resolve(); });
            }
        });
        window.webxdc = {
            selfAddr: meta.selfAddr,
            selfName: meta.selfName,
            sendUpdateInterval: 1000,
            sendUpdateMaxSize: meta.maxSize,
            sendUpdate: function (update, descr) {
                var copy = JSON.parse(JSON.stringify(update));
                post({ type: "xdc.sendUpdate", update: copy, descr: descr == null ? "" : String(descr) });
            },
            setUpdateListener: function (callback, serial) {
                listener = callback;
                return new Promise(function (resolve) {
                    waiting.push(resolve);
                    post({ type: "xdc.listen", serial: Number(serial) || 0 });
                });
            },
            getAllUpdates: function () { return Promise.resolve([]); },
            joinRealtimeChannel: function () {
                if (realtime) throw new Error("Already joined a realtime channel. Leave it first.");
                var channel = { listener: null, left: false };
                realtime = channel;
                post({ type: "xdc.rtJoin" });
                return {
                    setListener: function (callback) {
                        if (channel.left) throw new Error("The realtime channel has been left.");
                        channel.listener = callback;
                    },
                    send: function (data) {
                        if (channel.left) throw new Error("The realtime channel has been left.");
                        if (!(data instanceof Uint8Array)) throw new Error("Realtime data must be a Uint8Array.");
                        if (data.length > meta.realtimeMaxSize) throw new Error("The realtime packet is too large.");
                        post({ type: "xdc.rtSend", data: data });
                    },
                    leave: function () {
                        if (channel.left) return;
                        channel.left = true;
                        channel.listener = null;
                        if (realtime === channel) realtime = null;
                        post({ type: "xdc.rtLeave" });
                    },
                };
            },
            sendToChat: function () { return Promise.reject(new Error("sendToChat is not supported here")); },
            importFiles: function () { return Promise.reject(new Error("importFiles is not supported here")); },
        };
    })();
