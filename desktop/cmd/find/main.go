// find DIR : answers searches, one a line, driven by the tests.
package main

import (
	"bufio"
	"encoding/json"
	"fmt"
	"os"

	"owlshare/owl"
)

type disk string

func (d disk) Drives() []string              { return []string{string(d)} }
func (d disk) Quiet(bool)                    {}
func (d disk) First() []string               { return []string{string(d) + "/Download", string(d) + "/Documents"} }
func (d disk) Skip(string, os.FileInfo) bool { return false }

func main() {
	f, in := owl.NewFinder(disk(os.Args[1])), bufio.NewScanner(os.Stdin)
	for in.Scan() {
		var m owl.M
		json.Unmarshal(in.Bytes(), &m)
		b, _ := json.Marshal(f.Find(m, nil))
		fmt.Println(string(b))
	}
}
