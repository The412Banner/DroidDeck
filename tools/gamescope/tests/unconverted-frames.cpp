#include "unconverted_frames.h"

#include <cassert>

int main()
{
	assert( gamut_wideness_past_neutral( -1.0f ) == 0.0f );
	assert( gamut_wideness_past_neutral( 0.0f ) == 0.0f );
	assert( gamut_wideness_past_neutral( 0.5f ) == 0.0f );
	assert( gamut_wideness_past_neutral( 0.75f ) == 0.5f );
	assert( gamut_wideness_past_neutral( 1.0f ) == 1.0f );

	assert( !colours_change( {} ) );

	colour_changes_t wideness;
	wideness.flGamutWideness = gamut_wideness_past_neutral( 0.5f );
	assert( !colours_change( wideness ) );
	wideness.flGamutWideness = gamut_wideness_past_neutral( 0.6f );
	assert( colours_change( wideness ) );

	colour_changes_t night;
	night.flNightModeTint = 0.2f;
	assert( colours_change( night ) );

	colour_changes_t white;
	white.bVirtualWhite = true;
	assert( colours_change( white ) );

	colour_changes_t look;
	look.bLook = true;
	assert( colours_change( look ) );

	colour_changes_t override;
	override.bLutOverride = true;
	assert( colours_change( override ) );
}
