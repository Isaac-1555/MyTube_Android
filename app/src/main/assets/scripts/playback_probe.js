(function() {
    if (window.__mytubePlaybackProbe) return;
    window.__mytubePlaybackProbe = true;

    // Passive debug probe. It only reads player/media state and reports it.
    // It never calls play, pause, seeks, writes DOM, or changes player state.

    var lastSentAt = 0;
    var lastKey = '';

    function hostOf(u) {
        try { return new URL(u, location.href).hostname; } catch (e) { return ''; }
    }

    function videoSnapshot(v, i) {
        var err = null;
        try {
            if (v.error) err = v.error.code + ':' + (v.error.message || '');
        } catch (e) {}
        var buffered = [];
        try {
            for (var b = 0; b < v.buffered.length && b < 6; b++) {
                buffered.push(Math.round(v.buffered.start(b)) + '-' + Math.round(v.buffered.end(b)));
            }
        } catch (e) {}
        var src = v.currentSrc || v.src || '';
        return {
            i: i,
            paused: !!v.paused,
            ended: !!v.ended,
            rs: v.readyState,
            ns: v.networkState,
            err: err,
            t: Math.round((v.currentTime || 0) * 10) / 10,
            dur: Math.round(v.duration || 0),
            buf: buffered.join(','),
            host: hostOf(src),
            inPlayer: !!(v.closest && v.closest('.html5-video-player, #movie_player'))
        };
    }

    function report(trigger) {
        try {
            if (!window.Android || !window.Android.onPlaybackDiag) return;
            var now = Date.now();
            var vids = document.querySelectorAll('video');
            var snap = [];
            for (var i = 0; i < vids.length && i < 4; i++) snap.push(videoSnapshot(vids[i], i));
            var player = document.getElementById('movie_player') || document.querySelector('.html5-video-player');
            var pState = null;
            var adShowing = null;
            var playerClass = null;
            try {
                if (player) {
                    playerClass = typeof player.className === 'string' ? player.className : '';
                    adShowing = /(^|\s)(ad-showing|ad-interrupting)(\s|$)/.test(playerClass);
                    if (typeof player.getPlayerState === 'function') pState = player.getPlayerState();
                }
            } catch (e) {}
            var msState = null;
            try { msState = navigator.mediaSession && navigator.mediaSession.playbackState; } catch (e) {}
            var key = trigger + '|' + pState + '|' + adShowing + '|' + JSON.stringify(snap);
            if (trigger !== 'probe' && key === lastKey) return;
            if (trigger !== 'probe' && now - lastSentAt < 400) return;
            lastKey = key;
            lastSentAt = now;
            var payload = {
                trigger: trigger,
                host: location.hostname,
                path: location.pathname,
                title: (document.title || '').slice(0, 120),
                vis: document.visibilityState,
                hidden: !!document.hidden,
                focus: document.hasFocus ? !!document.hasFocus() : null,
                uaActive: !!(navigator.userActivation && navigator.userActivation.isActive),
                uaEver: !!(navigator.userActivation && navigator.userActivation.hasBeenActive),
                msState: msState,
                playerState: pState,
                adShowing: adShowing,
                playerClass: (playerClass || '').slice(0, 160),
                videos: snap,
                flags: {
                    bgMode: !!window.MyTubeBgMode,
                    userPaused: !!window.MyTubeUserPaused,
                    autoResume: !!window.MyTubeAutoResume,
                    pipKeepAliveOn: !!window.MyTubePipKeepAliveOn,
                    pipPauseGuard: !!window.MyTubePipPauseGuard,
                    pipOn: !!window.MyTubePipOn,
                    fsCssOn: !!window.MyTubeFsCssOn
                }
            };
            window.Android.onPlaybackDiag(JSON.stringify(payload));
        } catch (e) {}
    }

    function addVideoListeners(v) {
        if (!v || v.__mytubeProbeBound) return;
        v.__mytubeProbeBound = true;
        ['play', 'playing', 'pause', 'stalled', 'waiting', 'error', 'emptied', 'ended', 'seeking', 'seeked']
            .forEach(function(t) {
                v.addEventListener(t, function() { report(t); });
            });
    }

    function scan() {
        var vids = document.querySelectorAll('video');
        for (var i = 0; i < vids.length; i++) addVideoListeners(vids[i]);
    }

    scan();
    try {
        var mo = new MutationObserver(function() { scan(); });
        mo.observe(document.documentElement, { childList: true, subtree: true });
    } catch (e) {}
    window.addEventListener('yt-navigate-finish', function() { scan(); report('navigate'); });
    window.addEventListener('pagehide', function() { report('pagehide'); });
    document.addEventListener('visibilitychange', function() { report('visibility'); }, true);
    report('probe');
})();
