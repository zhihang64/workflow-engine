/**
 * 数据模型根包：各层之间传递的数据结构，只有字段与取值约束，不含业务逻辑。
 *
 * <p>子包划分（M1 起）：{@code entity} 数据库实体、{@code dto} 入参、
 * {@code vo} 出参、{@code enums} 枚举常量。
 *
 * <p>依赖方向：被所有层依赖；它自己不依赖任何业务包——保持纯净，各层才能安全引用。
 */
package com.workflow.engine.model;
