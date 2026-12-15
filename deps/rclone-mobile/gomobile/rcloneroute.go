package gomobile

import (
	"github.com/Sadab-Munshi/Trio/deps/rclone-mobile/rcloneroute"
	"github.com/Sadab-Munshi/Trio/deps/rclone-mobile/tsnet"
)

// RcloneSetSocks sets socks_proxy ("user:pass@host:port") for every SFTP and
// FTP remote created from now on, or unsets it with "", so they follow the
// backup scope through the local SOCKS5 entry. A change clears rclone's fs
// cache. Returns {"ok":true,"result":{"changed":b}} or {"ok":false,...}.
func RcloneSetSocks(socks string) string {
	changed, err := rcloneroute.SetSocks(socks, tsnet.Logf)
	return envelope(marshal(map[string]bool{"changed": changed}), err)
}
