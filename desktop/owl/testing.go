package owl

// These let the test program drive an engine.

// View is one transfer as the screen would show it.
func (e *Engine) View() []M {
	l := []M{}
	for _, j := range e.all() {
		l = append(l, j.json())
	}
	return l
}

// Find gives the device of that name, if it is in sight.
func (e *Engine) Find(name string) *Target {
	for _, p := range e.disco.list() {
		if p.str("name") == name {
			return e.disco.target(p.str("id"))
		}
	}
	return nil
}
