package com.forestrytracker;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

@Getter
@RequiredArgsConstructor
enum BonusLog
{
	NATURE_OFFERINGS("Nature offerings bonus"),
	KANDARIN_HEADGEAR("Kandarin headgear bonus");

	private final String displayName;
}
