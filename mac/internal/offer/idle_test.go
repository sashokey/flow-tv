package offer

import (
	"context"
	"encoding/hex"
	"io"
	"net/http"
	"os/exec"
	"testing"
	"testing/synctest"
	"time"
)

func TestPausedPlaybackSurvivesMetadataChange(t *testing.T) {
	f, data := video(t)
	session, client := fixture(t, context.Background(), f)
	response, err := metadata(client, session)
	if err != nil {
		t.Fatal(err)
	}
	meta, err := io.ReadAll(response.Body)
	if closeErr := response.Body.Close(); closeErr != nil {
		t.Fatal(closeErr)
	}
	if err != nil || len(meta) != 346 {
		t.Fatal("metadata", err)
	}
	uri := session.base() + hex.EncodeToString(meta[74:106])
	tag := session.source.etag()
	checkRange(t, client, uri, tag, 0, 65535, 206, data)
	signal := func(path string) {
		t.Helper()
		reply, e := client.Post(uri+path, "application/octet-stream", nil)
		if e != nil {
			t.Fatal(e)
		}
		if closeErr := reply.Body.Close(); closeErr != nil {
			t.Fatal(closeErr)
		}
		if reply.StatusCode != http.StatusNoContent || reply.Header.Get("Flow-Playback") != "started" {
			t.Fatal(path, reply.StatusCode)
		}
	}
	signal("/started")
	if err = exec.Command("/usr/bin/xattr", "-w", "local.flowtv.sample", "changed", f.Name()).Run(); err != nil {
		t.Fatal(err)
	}
	for range 4 {
		signal("/heartbeat")
	}
	checkRange(t, client, uri, tag, 65536, 131071, 206, data)
}

func TestStartedSessionSurvivesNetworkLoss(t *testing.T) {
	synctest.Test(t, func(t *testing.T) {
		s := launchSession()
		s.start.metadataSent()
		if !s.start.acknowledge() {
			t.Fatal("start")
		}
		s.renew()
		time.Sleep(3 * time.Minute)
		if time.Now().UnixNano() >= s.lease.Load() {
			t.Fatal("sender discarded paused session")
		}
		s.renew()
		time.Sleep(14 * time.Minute)
		if time.Now().UnixNano() >= s.lease.Load() {
			t.Fatal("recovered heartbeat did not renew")
		}
		time.Sleep(2 * time.Minute)
		if time.Now().UnixNano() <= s.lease.Load() {
			t.Fatal("abandoned session kept the sender awake")
		}
	})
}
