package com.pocketbar.launcher;

/** Our own copy of java.util.function.Supplier, which Android only has from 7.0 on. */
public interface Supplier<T> { T get(); }
