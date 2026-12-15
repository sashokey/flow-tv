package main

import (
	"fmt"
	"go/ast"
	"go/parser"
	"go/token"
	"io/fs"
	"log"
	"path/filepath"
)

func checkFile(path string, entry fs.DirEntry, err error) error {
	if err != nil || entry.IsDir() || filepath.Ext(path) != ".go" {
		return err
	}
	files := token.NewFileSet()
	source, err := parser.ParseFile(files, path, nil, parser.SkipObjectResolution)
	if err != nil {
		return err
	}
	ast.Inspect(source, func(node ast.Node) bool {
		switch value := node.(type) {
		case *ast.InterfaceType:
			if len(value.Methods.List) == 0 {
				err = fmt.Errorf("%s: empty interface", files.Position(value.Pos()))
			}
		case *ast.Ident:
			if value.Name == "any" {
				err = fmt.Errorf("%s: untyped value", files.Position(value.Pos()))
			}
		}
		return err == nil
	})
	return err
}

func main() {
	if err := filepath.WalkDir(".", checkFile); err != nil {
		log.Fatal(err)
	}
	if err := checkInferred(); err != nil {
		log.Fatal(err)
	}
}
